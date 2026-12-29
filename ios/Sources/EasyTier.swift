import Foundation
import Darwin

// The only destination is the TLS-pinned Codex gateway. ET never takes
// ownership of a system network, proxy configuration or VPN interface.
struct ETNetwork: Codable, Equatable {
    var name = ""
    var secret = ""
    var peers = "tcp://public.easytier.cn:11010"
    var cidr: String?
    var networkCidr: String?
    var dhcp: Bool? = true

    static func endpoint(_ text: String) throws -> URL {
        let input = text.hasPrefix("https://") ? String(text.dropFirst(8)) : text
        let parts = input.split(separator: ":", omittingEmptySubsequences: false)
        guard (1...2).contains(parts.count), ipv4(String(parts[0])) != nil,
              parts.count == 1 || parts[1].wholeMatch(of: #/[0-9]{1,5}/#) != nil,
              let port = Int(parts.count == 1 ? "9443" : String(parts[1])), (1...65535).contains(port),
              let url = URL(string: "https://\(parts[0]):\(port)") else { throw LANError.invalidNetwork }
        return url
    }

    private static func ipv4(_ s: String) -> UInt32? {
        let octets = s.split(separator: ".", omittingEmptySubsequences: false)
        guard octets.count == 4 else { return nil }
        var value: UInt32 = 0
        for octet in octets {
            guard let n = UInt8(octet), String(n) == octet else { return nil }
            value = (value << 8) | UInt32(n)
        }
        return value
    }

    func validated(_ destination: URL) throws -> ETNetwork {
        guard let host = destination.host, let target = Self.ipv4(host), let port = destination.port,
              (1...65535).contains(port), destination.absoluteString == "https://\(host):\(port)",
              ![0,127].contains(target >> 24), target >> 24 < 224,
              !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              name.utf16.count <= 128, secret.utf16.count <= 512, peers.utf8.count <= 4096,
              !name.contains("\0"), !secret.contains("\0") else { throw LANError.invalidNetwork }
        let auto = dhcp ?? (cidr == nil)
        guard auto == (cidr == nil) else { throw LANError.invalidNetwork }
        let subnet = (auto ? networkCidr ?? "\(host)/24" : cidr ?? "").split(separator: "/", omittingEmptySubsequences: false)
        guard subnet.count == 2, subnet[1].wholeMatch(of: #/[0-9]{1,2}/#) != nil,
              let prefix = Int(subnet[1]), (8...30).contains(prefix),
              let local = Self.ipv4(String(subnet[0])) else { throw LANError.invalidNetwork }
        let mask = UInt32.max << (32 - prefix)
        let network = target & mask
        let broadcast = network | ~mask
        guard network == local & mask, target != network, target != broadcast,
              local != network, local != broadcast, auto || target != local else { throw LANError.invalidNetwork }
        let entries = peers.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
        guard (1...16).contains(entries.count) else { throw LANError.invalidNetwork }
        for entry in entries {
            guard let uri = URL(string: entry, encodingInvalidCharacters: false),
                  ["tcp","udp","ws","wss","quic","wg"].contains(uri.scheme ?? ""),
                  let peer = uri.host, !peer.isEmpty, uri.user == nil, uri.password == nil,
                  uri.port.map({ (1...65535).contains($0) }) ?? (uri.scheme == "ws" || uri.scheme == "wss"),
                  Self.ipv4(peer).map({ ($0 & mask) != network }) ?? (peer.wholeMatch(of: #/[0-9.]+/#) == nil)
            else { throw LANError.invalidNetwork }
        }
        var copy = self
        copy.dhcp = auto
        copy.name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.peers = entries.joined(separator: "\n")
        return copy
    }

    func config(target: URL, instance: String, port: UInt16) throws -> String {
        let checked = try validated(target)
        func quote(_ s: String) throws -> String {
            let encoder = JSONEncoder()
            encoder.outputFormatting = .withoutEscapingSlashes
            return String(decoding: try encoder.encode(s), as: UTF8.self)
                .replacingOccurrences(of: "\u{7f}", with: "\\u007f")
        }
        let ip = try checked.cidr.map { "ipv4 = \(try quote($0))" } ?? ""
        let nodes = try checked.peers.split(separator: "\n").map {
            "[[peer]]\nuri = \(try quote(String($0)))"
        }.joined(separator: "\n")
        return """
        instance_name = \(try quote(instance))
        hostname = "codex-lan-ios"
        dhcp = \(checked.cidr == nil)
        \(ip)
        listeners = []
        [[port_forward]]
        bind_addr = "127.0.0.1:\(port)"
        dst_addr = "\(target.host!):\(target.port!)"
        proto = "tcp"
        [network_identity]
        network_name = \(try quote(checked.name))
        network_secret = \(try quote(checked.secret))
        \(nodes)
        [flags]
        no_tun = true
        use_smoltcp = true
        enable_encryption = true
        enable_ipv6 = false
        """
    }
}

final class ETLink {
    #if CODEX_LAN_ET
    static let supported = true
    #else
    static let supported = false
    #endif
    private let instance = "codex-ios-" + UUID().uuidString
    let url: URL
    private let startup: Task<Bool, Never>

    init(_ network: ETNetwork, target: URL) throws {
        #if CODEX_LAN_ET
        var socketAddress = sockaddr_in()
        socketAddress.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        socketAddress.sin_family = sa_family_t(AF_INET)
        socketAddress.sin_addr.s_addr = inet_addr("127.0.0.1")
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw LANError.networkUnavailable }
        var size = socklen_t(MemoryLayout<sockaddr_in>.size)
        let bound = withUnsafeMutablePointer(to: &socketAddress) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(fd, $0, size) == 0 && getsockname(fd, $0, &size) == 0
            }
        }
        close(fd)
        let port = UInt16(bigEndian: socketAddress.sin_port)
        guard bound, port != 0, let url = URL(string: "https://127.0.0.1:\(port)") else { throw LANError.networkUnavailable }
        self.url = url
        let config = try network.config(target: target, instance: instance, port: port)
        startup = Task.detached(priority: .utility) {
            config.withCString { easytier_ios_run_instance($0) == 0 }
        }
        #else
        throw LANError.networkUnavailable
        #endif
    }

    func check() async throws {
        guard await startup.value else { throw LANError.networkUnavailable }
    }

    deinit {
        #if CODEX_LAN_ET
        let key = instance, task = startup
        Task.detached(priority: .utility) {
            if await task.value { _ = key.withCString { easytier_ios_delete_instance($0) } }
        }
        #endif
    }
}
