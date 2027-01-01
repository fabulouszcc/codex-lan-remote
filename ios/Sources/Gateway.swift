import Foundation
import Security
import CryptoKit

// A separate ephemeral connection pool per pinned computer. The gateway serves
// a self-signed leaf on several IPs, so its full DER fingerprint is the identity.
private final class PinnedTransport: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let endpoint: URL
    let fingerprint: String
    init(_ endpoint: URL, _ fingerprint: String) {
        self.endpoint = endpoint
        self.fingerprint = fingerprint
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let space = challenge.protectionSpace
        guard space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              space.host == endpoint.host, space.port == endpoint.port,
              let trust = space.serverTrust,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
              let leaf = chain.first,
              SHA256.hash(data: SecCertificateCopyData(leaf) as Data)
                .map({ String(format: "%02x", $0) }).joined() == fingerprint,
              let start = SecCertificateCopyNotValidBeforeDate(leaf),
              let end = SecCertificateCopyNotValidAfterDate(leaf),
              (start as Date) <= Date(), Date() <= (end as Date),
              SecTrustSetPolicies(trust, SecPolicyCreateBasicX509()) == errSecSuccess,
              SecTrustSetAnchorCertificates(trust, [leaf] as CFArray) == errSecSuccess,
              SecTrustSetAnchorCertificatesOnly(trust, true) == errSecSuccess,
              SecTrustSetNetworkFetchAllowed(trust, false) == errSecSuccess,
              SecTrustEvaluateWithError(trust, nil)
        else { completionHandler(.cancelAuthenticationChallenge, nil); return }
        completionHandler(.useCredential, URLCredential(trust: trust))
    }

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

final class Gateway {
    private let tunnel: ETLink?
    private let requiresTunnel: Bool
    private let address: URL
    private let session: URLSession
    private let token: String?
    let fingerprint: String

    private init(_ target: URL, _ pin: String, token: String?, network: ETNetwork? = nil, viaET: Bool = false) {
        requiresTunnel = viaET
        let link = viaET ? network.flatMap { try? ETLink($0, target: target) } : nil
        tunnel = link
        let address = link?.url ?? target
        self.address = address
        self.fingerprint = pin
        self.token = token
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.urlCredentialStorage = nil
        configuration.httpCookieStorage = nil
        configuration.timeoutIntervalForRequest = 35
        configuration.timeoutIntervalForResource = 45
        configuration.tlsMinimumSupportedProtocolVersion = .TLSv12
        session = URLSession(configuration: configuration, delegate: PinnedTransport(address, pin), delegateQueue: nil)
    }

    convenience init(_ computer: Computer) {
        self.init(computer.address, computer.id, token: computer.token, network: computer.network, viaET: computer.viaET == true)
    }

    deinit { session.invalidateAndCancel() }

    private func request<T: Decodable>(_ method: String, query: [URLQueryItem] = [],
                                       body: [String: Any]? = nil, key: String? = nil) async throws -> T {
        let payload = try body.map { try JSONSerialization.data(withJSONObject: $0) }
        guard (payload?.count ?? 0) <= 65_536 else { throw LANError.notDelivered }
        let data = try await transport(method, query: query, payload: payload, key: key)
        return try JSONDecoder().decode(T.self, from: data)
    }

    private func transport(_ method: String, query: [URLQueryItem], payload: Data? = nil,
                           key: String? = nil, delete: Bool = false) async throws -> Data {
        if requiresTunnel {
            guard let tunnel else { throw LANError.networkUnavailable }
            try await tunnel.check()
        }
        guard address.scheme == "https", address.host != nil, address.port != nil,
              address.user == nil, address.password == nil, address.path.isEmpty,
              address.query == nil, address.fragment == nil else { throw LANError.invalidPairing }
        let endpoint = address.appending(path: "v1/\(method)").appending(queryItems: query)
        var request = URLRequest(url: endpoint)
        if let payload {
            request.httpMethod = "POST"
            request.httpBody = payload
            request.setValue(method == "attachments" ? "application/octet-stream" : "application/json",
                             forHTTPHeaderField: "Content-Type")
        } else if delete { request.httpMethod = "DELETE" }
        if let token { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        if let key { request.setValue(key, forHTTPHeaderField: "Idempotency-Key") }
        // The overlay starts asynchronously. Retry only safe discovery reads,
        // never a command, attachment upload or a pairing submission.
        let readOnly = payload == nil && !delete && ["info", "threads"].contains(method)
        let attempts = requiresTunnel && readOnly ? 10 : 1
        var result: (Data, URLResponse)?
        let deadline = Date().addingTimeInterval(16)
        for attempt in 0..<attempts {
            try Task.checkCancellation()
            do {
                result = try await session.data(for: request)
                break
            } catch let failure as URLError where attempt + 1 < attempts && Date() < deadline &&
                [.cannotConnectToHost, .networkConnectionLost, .secureConnectionFailed, .timedOut].contains(failure.code) {
                try await Task.sleep(for: .milliseconds(650))
            }
        }
        guard let (data, response) = result else { throw LANError.networkUnavailable }
        guard let http = response as? HTTPURLResponse else { throw LANError.unsupported }
        if http.statusCode != 200 {
            if method == "command", (try? JSONDecoder().decode(ErrorResponse.self, from: data))?.notDelivered == true {
                throw LANError.notDelivered
            }
            throw LANError.request(http.statusCode)
        }
        return data
    }

    private struct ErrorResponse: Decodable { let notDelivered: Bool? }
    private struct Info: Decodable { let pairingOpen: Bool; let `protocol`: Int }
    private struct Session: Decodable { let token: String; let deviceName: String; let `protocol`: Int }
    private struct Selected: Decodable { let selected: String }
    private struct Acknowledgement: Decodable { let accepted: Bool }

    static func pair(_ qr: Pairing, replacing previous: Computer?, network: ETNetwork? = nil) async throws -> Computer {
        let channel = Gateway(qr.address, qr.fingerprint, token: nil, network: network, viaET: network != nil)
        let info: Info = try await channel.request("info")
        guard info.protocol == 1 else { throw LANError.unsupported }
        guard info.pairingOpen, qr.expires.map({ $0 > Date() }) ?? true else { throw LANError.expired }
        var fields = ["name": "Codex LAN · iOS", "code": qr.code]
        if let previous, previous.id == qr.fingerprint { fields["replaceToken"] = previous.token }
        let session: Session = try await channel.request("pair", body: fields)
        guard session.protocol == 1, session.token.wholeMatch(of: #/[a-f0-9]{64}/#) != nil
        else { throw LANError.unsupported }
        return Computer(id: qr.fingerprint, name: session.deviceName, address: qr.address, token: session.token,
                        lanAddress: network == nil ? qr.address : (previous?.lanAddress ?? (previous?.viaET == true ? nil : previous?.address)),
                        etAddress: network != nil ? qr.address : previous?.etAddress,
                        network: network ?? previous?.network, viaET: network != nil)
    }

    func catalog() async throws -> Catalog { try await request("threads") }
    func chats() async throws -> [Chat] { try await catalog().threads }

    func create(base: String, name: String, key: String) async throws -> Chat {
        try await request("threads/new", body: ["baseThreadId": base, "name": name], key: key)
    }

    func usage() async throws -> Usage { try await request("usage") }

    func models(_ chat: String) async throws -> ModelCatalog {
        try await request("models", query: [.init(name: "threadId", value: chat)])
    }

    func skills(_ chat: String) async throws -> [Skill] {
        struct List: Decodable { let skills: [Skill] }
        let list: List = try await request("commands", query: [.init(name: "threadId", value: chat)])
        return list.skills
    }

    func file(_ ref: FileRef, in chat: String) async throws -> Data {
        let query = [URLQueryItem(name: "threadId", value: chat), .init(name: "id", value: ref.id)]
        for delay in [300, 700, 1400] {
            do { return try await transport("file", query: query) }
            catch LANError.request(429) { try await Task.sleep(for: .milliseconds(delay)) }
        }
        return try await transport("file", query: query)
    }

    func upload(_ file: LocalFile, to chat: String) async throws -> String {
        let data = try await transport("attachments", query: [.init(name: "threadId", value: chat),
            .init(name: "name", value: file.name)], payload: file.data)
        let ref = try JSONDecoder().decode(FileRef.self, from: data)
        guard UUID(uuidString: ref.id) != nil else { throw LANError.notDelivered }
        return ref.id
    }

    func discardUploads(_ ids: [String], in chat: String) async {
        for id in ids {
            _ = try? await transport("attachments", query: [.init(name: "threadId", value: chat),
                .init(name: "id", value: id)], delete: true)
        }
    }

    func select(_ chat: String) async throws {
        let result: Selected = try await request("select", body: ["threadId": chat])
        guard result.selected == chat else { throw LANError.mismatched }
    }

    func state(after: Int? = nil) async throws -> Snapshot {
        try await request("state", query: after.map { [URLQueryItem(name: "after", value: String($0))] } ?? [])
    }

    func foregroundUpdate(_ chat: String, after previous: ChatUpdate? = nil) async throws -> ChatUpdate {
        let scope = Scope(computer: fingerprint, thread: chat)
        let fullQuery = [URLQueryItem(name: "live", value: "1"), URLQueryItem(name: "delta", value: "1")]
        var query = fullQuery
        if let previous, previous.scope == scope {
            query.append(URLQueryItem(name: "after", value: String(previous.version)))
        }
        let state: Snapshot = try await request("state", query: query)
        try Task.checkCancellation()
        do {
            return try ChatUpdate(state, scope: scope, after: previous)
        } catch is ChatUpdate.MissingBaseline {
            // A cancelled request can advance the gateway's window before its
            // response arrives. Start a fresh window immediately, once.
            guard previous != nil else { throw LANError.mismatched }
            let fresh: Snapshot = try await request("state", query: fullQuery)
            return try ChatUpdate(fresh, scope: scope)
        }
    }

    func send(_ operation: Operation, text: String) async throws {
        try await submit(operation, fields: operation.body(text))
    }

    func submit(_ operation: Operation, fields: [String: Any]) async throws {
        guard operation.scope.computer == fingerprint else { throw LANError.mismatched }
        var payload = fields
        payload["op"] = operation.op
        payload["threadId"] = operation.scope.thread
        payload["turnId"] = operation.turnId
        let ack: Acknowledgement = try await request("command", body: payload, key: operation.id)
        guard ack.accepted else { throw LANError.unsupported }
    }

    func receipt(_ operation: Operation) async throws -> String {
        guard operation.scope.computer == fingerprint else { throw LANError.mismatched }
        let result: Receipt = try await request("receipt", query: [URLQueryItem(name: "id", value: operation.id)])
        return result.outcome(operation)
    }
}
