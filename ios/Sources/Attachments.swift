import SwiftUI
import QuickLook
import PhotosUI
import ImageIO

extension LocalFile {
    private static func read(_ url: URL) throws -> Data {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
        guard values.isRegularFile == true, let size = values.fileSize, size > 0,
              size <= limit else { throw LANError.attachmentLimit }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        return try handle.read(upToCount: limit + 1) ?? Data()
    }

    static func collect(_ urls: [URL]) async throws -> [Self] {
        try await Task.detached(priority: .userInitiated) {
            var total = 0
            guard urls.count <= 8 else { throw LANError.attachmentLimit }
            return try urls.map { url in
                let bytes = try read(url)
                total += bytes.count
                guard total <= limit * 2 else { throw LANError.attachmentLimit }
                return try Self(url.lastPathComponent, data: bytes)
            }
        }.value
    }

    static func collect(_ items: [PhotosPickerItem]) async throws -> [Self] {
        var photos = [Self]()
        var total = 0
        for item in items {
            guard let bytes = try await item.loadTransferable(type: Data.self), bytes.count <= limit,
                  let source = CGImageSourceCreateWithData(bytes as CFData, nil),
                  let typeID = CGImageSourceGetType(source), let type = UTType(typeID as String)
            else { throw LANError.attachmentLimit }
            let name = "IMG-" + UUID().uuidString.prefix(8)
            let file: Self
            if [.jpeg, .png, .webP, .gif, .bmp].contains(type) {
                file = try Self(name + "." + (type.preferredFilenameExtension ?? "jpg"), data: bytes)
            } else {
                guard let jpeg = thumbnail(bytes, pixels: 4096)?.jpegData(compressionQuality: 0.94)
                else { throw LANError.unsupported }
                file = try Self(name + ".jpg", data: jpeg)
            }
            total += file.data.count
            guard total <= limit * 2 else { throw LANError.attachmentLimit }
            photos.append(file)
        }
        return photos
    }

    static func thumbnail(_ data: Data, pixels: Int) -> UIImage? {
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
             kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: pixels]
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }
}

private struct Preview: ViewModifier {
    let file: LocalFile?
    let trigger: Int
    @State private var url: URL?
    @State private var directory: URL?
    @State private var failed = false

    func body(content: Content) -> some View {
        content.quickLookPreview($url)
            .onChange(of: trigger) {
                guard let file else { return }
                let dir = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
                let name = (file.name as NSString).lastPathComponent
                guard !["", ".", "..", "/"].contains(name) else { failed = true; return }
                let target = dir.appending(component: name)
                do {
                    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: false)
                    try file.data.write(to: target, options: [.atomic, .completeFileProtection])
                    directory = dir
                    url = target
                } catch {
                    try? FileManager.default.removeItem(at: dir)
                    failed = true
                }
            }
            .onChange(of: url) { _, current in if current == nil { cleanup() } }
            .onDisappear { cleanup() }
            .alert("无法预览此文件", isPresented: $failed) { Button("知道了") {} }
    }
    private func cleanup() {
        if let directory { try? FileManager.default.removeItem(at: directory) }
        directory = nil
    }
}

struct DraftBar: View {
    let scope: Scope
    let busy: Bool
    @EnvironmentObject private var store: Store
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                if let skill = store.skills[scope] {
                    Label(skill.name, systemImage: "sparkles").font(.footnote)
                    Button("取消技能", systemImage: "xmark.circle.fill") { store.skills[scope] = nil }
                        .labelStyle(.iconOnly).disabled(busy)
                }
                ForEach(store.attachments[scope] ?? []) { file in
                    HStack {
                        DraftPreview(file: file)
                        Button("移除 \(file.name)", systemImage: "xmark.circle.fill") {
                            store.attachments[scope]?.removeAll { $0.id == file.id }
                        }.labelStyle(.iconOnly).disabled(busy)
                    }.padding(6).background(LANStyle.field, in: RoundedRectangle(cornerRadius: 10))
                }
            }.padding(.horizontal, 10)
        }
    }
}

private struct DraftPreview: View {
    let file: LocalFile
    @State private var preview = 0
    @State private var image: UIImage?
    var body: some View {
        Button { preview += 1 } label: {
            if let image {
                Image(uiImage: image).resizable().scaledToFill().frame(width: 48, height: 48)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
            } else {
                Label(file.name, systemImage: "doc").font(.footnote).lineLimit(1).frame(maxWidth: 160)
            }
        }
        .accessibilityLabel(file.name)
        .modifier(Preview(file: file, trigger: preview))
        .task { image = LocalFile.thumbnail(file.data, pixels: 150) }
    }
}

struct ChatFile: View {
    let ref: FileRef
    let api: Gateway
    let thread: String
    @State private var file: LocalFile?
    @State private var image: UIImage?
    @State private var failure: String?
    @State private var loading = false
    @State private var preview = 0

    var body: some View {
        Button {
            if file != nil { preview += 1 }
            else { Task { await load(show: ref.kind != "image") } }
        } label: {
            if let image {
                Image(uiImage: image).resizable().scaledToFit()
                    .frame(maxWidth: 280, maxHeight: 280)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
            } else if loading {
                ProgressView("读取 \(ref.name)…").font(.footnote)
            } else {
                Label(failure ?? ref.label ?? ref.name, systemImage: ref.kind == "image" ? "photo" : "doc")
                    .font(.footnote).lineLimit(2).padding(10)
                    .background(LANStyle.field, in: RoundedRectangle(cornerRadius: 12))
            }
        }.disabled(loading)
        .accessibilityLabel(failure ?? ref.name)
        .accessibilityIdentifier(image == nil ? "file." + ref.name : "image." + ref.name)
        .modifier(Preview(file: file, trigger: preview))
        .task(id: ref.id) {
            file = nil
            image = nil
            failure = nil
            if ref.kind == "image" { await load(show: false) }
        }
    }

    private func load(show: Bool) async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        do {
            let data = try await api.file(ref, in: thread)
            try Task.checkCancellation()
            let received = try LocalFile(ref.name, data: data)
            if ref.kind == "image" {
                guard let thumb = LocalFile.thumbnail(data, pixels: 1024) else { throw LANError.unsupported }
                image = thumb
            }
            file = received
            if show { preview += 1 }
        } catch {
            if !Task.isCancelled { failure = "\(ref.name) · 读取失败，点击重试" }
        }
    }
}
