import SwiftUI
#if os(iOS)
import VisionKit
import Vision
import AVFoundation
#endif

struct PairView: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State private var pasted = ""
    @State private var pairing: Pairing?
    @State private var error: String?
    @State private var loading = false
    @State private var scan = false
    @State private var useET = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text(pairing == nil ? "在电脑端生成配对二维码" : "核对电脑")
                        .font(.headline)
                    VStack(alignment: .leading, spacing: 12) {
                        if let pairing {
                            LabeledContent("地址", value: pairing.address.absoluteString)
                            Text("SHA-256").font(.caption).foregroundStyle(LANStyle.muted)
                            Text(pairing.fingerprint).font(.system(.footnote, design: .monospaced))
                                .fixedSize(horizontal: false, vertical: true)
                            if let settings = pairing.suggestedNetwork, ETLink.supported {
                                Toggle("导入组网并使用内置 ET", isOn: $useET)
                                Text(useET ? "将加入「\(settings.name)」，仅转发这台电脑的聊天流量。" : "已在相同网络时可直接配对。")
                                    .font(.footnote).foregroundStyle(LANStyle.muted)
                            } else if pairing.existingNetwork {
                                Text("请先通过已有 EasyTier 入网。这里仅连接电脑。")
                                    .font(.footnote).foregroundStyle(LANStyle.muted)
                            }
                            Button("确认配对") {
                                loading = true
                                Task {
                                    defer { loading = false }
                                    do { try await store.pair(pairing, network: useET ? pairing.suggestedNetwork : nil); dismiss() }
                                    catch { self.error = LANError.message(error) }
                                }
                            }.buttonStyle(LANAction())
                            Button("换一个配对码") { self.pairing = nil; error = nil }
                                .buttonStyle(LANAction(primary: false))
                        } else {
                            #if os(iOS)
                            if DataScannerViewController.isSupported {
                                Button("扫码添加电脑", systemImage: "qrcode.viewfinder") {
                                    Task {
                                        if await AVCaptureDevice.requestAccess(for: .video),
                                           DataScannerViewController.isAvailable { scan = true }
                                        else { error = "相机不可用，可以粘贴配对信息。" }
                                    }
                                }.buttonStyle(LANAction())
                            }
                            #endif
                            SecureField("粘贴配对信息", text: $pasted)
                                .autocorrectionDisabled()
                                #if os(iOS)
                                .textInputAutocapitalization(.never)
                                .keyboardType(.asciiCapable)
                                #endif
                                .textFieldStyle(.plain).font(.subheadline)
                                .padding(.horizontal, 14).frame(minHeight: 48)
                                .background(LANStyle.field, in: RoundedRectangle(cornerRadius: 14))
                            Button("读取配对信息") { parse(pasted) }
                                .buttonStyle(LANAction()).disabled(pasted.isEmpty)
                        }
                    }
                    .padding(16).background(LANStyle.card, in: RoundedRectangle(cornerRadius: 22))
                    if loading { ProgressView("验证并连接电脑…") }
                    if let error { Text(error).foregroundStyle(.red).font(.subheadline) }
                    if pairing == nil {
                        Text("请使用电脑端「手机连接」里生成的完整配对信息。已有电脑和组网设置会保留。")
                            .foregroundStyle(LANStyle.muted).font(.footnote).lineSpacing(4)
                    }
                }.padding(20)
            }
            .foregroundStyle(LANStyle.foreground)
            .background(LANStyle.background.ignoresSafeArea())
            .disabled(loading)
            .navigationTitle("添加电脑")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(loading) } }
        }
        .interactiveDismissDisabled(loading)
        #if os(iOS)
        .sheet(isPresented: $scan) {
            NavigationStack {
                QRScanner { input in
                    scan = false
                    if let input { parse(input) } else { error = "扫描失败，请粘贴配对信息。" }
                }
                .navigationTitle("扫描二维码")
                .toolbar { Button("取消") { scan = false } }
            }
        }
        #endif
    }

    private func parse(_ source: String) {
        pasted = ""
        error = nil
        do { useET = false; pairing = try Pairing(source) }
        catch { self.error = LANError.message(error) }
    }
}

#if os(iOS)
private struct QRScanner: UIViewControllerRepresentable {
    let finish: (String?) -> Void

    @MainActor final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        var finish: ((String?) -> Void)?
        init(_ finish: @escaping (String?) -> Void) { self.finish = finish }
        func dataScanner(_ dataScanner: DataScannerViewController,
                         didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            for case .barcode(let code) in addedItems {
                if let text = code.payloadStringValue {
                    dataScanner.stopScanning()
                    finish?(text)
                    finish = nil
                    return
                }
            }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(finish) }
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
                                                recognizesMultipleItems: false, isHighlightingEnabled: true)
        scanner.delegate = context.coordinator
        return scanner
    }
    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {
        guard !scanner.isScanning, context.coordinator.finish != nil else { return }
        Task { @MainActor in
            do { try scanner.startScanning() } catch { context.coordinator.finish?(nil) }
        }
    }
    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
        coordinator.finish = nil
        scanner.stopScanning()
    }
}
#endif
