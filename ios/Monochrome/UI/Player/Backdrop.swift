import MetalKit
import SwiftUI

struct AnimatedBackdrop: View {
    let artwork: String?
    let accent: Color
    let playing: Bool
    @State private var cover: UIImage?
    @State private var failed = false

    init(artwork: String?, accent: Color, playing: Bool) {
        self.artwork = artwork
        self.accent = accent
        self.playing = playing
        _cover = State(initialValue: artwork.flatMap { ImagePipeline.cached($0, pixels: 64) })
    }

    var body: some View {
        ZStack {
            LinearGradient(stops: [
                .init(color: accent.darken(0.45), location: 0),
                .init(color: accent.darken(0.8), location: 0.6),
                .init(color: .black, location: 1),
            ], startPoint: .top, endPoint: .bottom)
            if !failed {
                FlowView(cover: cover, playing: playing, failed: $failed)
                    .opacity(cover == nil ? 0 : 1)
                    .animation(.easeInOut(duration: 1.1), value: cover == nil)
            }
            LinearGradient(stops: [
                .init(color: .black.opacity(0.3), location: 0),
                .init(color: .black.opacity(0.4), location: 0.5),
                .init(color: .black.opacity(0.68), location: 1),
            ], startPoint: .top, endPoint: .bottom)
        }
        .ignoresSafeArea()
        .task(id: artwork) {
            guard let artwork, let img = await ImagePipeline.shared.image(artwork, pixels: 64) else { return }
            cover = img
        }
    }
}

private struct FlowView: UIViewRepresentable {
    let cover: UIImage?
    let playing: Bool
    @Binding var failed: Bool

    func makeCoordinator() -> FlowRenderer { FlowRenderer() }

    func makeUIView(context: Context) -> MTKView {
        let view = MTKView()
        let r = context.coordinator
        guard r.setup(view) else {
            DispatchQueue.main.async { failed = true }
            return view
        }
        return view
    }

    func updateUIView(_ view: MTKView, context: Context) {
        let r = context.coordinator
        r.playing = playing
        if let cover { r.setCover(cover) }
    }
}

@MainActor
final class FlowRenderer: NSObject, MTKViewDelegate {
    private var device: MTLDevice?
    private var queue: MTLCommandQueue?
    private var pipeline: MTLRenderPipelineState?
    private var from: MTLTexture?
    private var to: MTLTexture?
    private var current: UIImage?
    private var mixStart: CFTimeInterval = 0
    private var clock: Double = 0
    private var last: CFTimeInterval = 0
    var playing = false

    func setup(_ view: MTKView) -> Bool {
        guard let device = MTLCreateSystemDefaultDevice(),
              let lib = device.makeDefaultLibrary(),
              let queue = device.makeCommandQueue() else { return false }
        let desc = MTLRenderPipelineDescriptor()
        desc.vertexFunction = lib.makeFunction(name: "backdropVertex")
        desc.fragmentFunction = lib.makeFunction(name: "backdropFragment")
        desc.colorAttachments[0].pixelFormat = .bgra8Unorm
        guard let pipeline = try? device.makeRenderPipelineState(descriptor: desc) else { return false }
        self.device = device
        self.queue = queue
        self.pipeline = pipeline
        view.device = device
        view.colorPixelFormat = .bgra8Unorm
        view.framebufferOnly = true
        view.autoResizeDrawable = false
        view.preferredFramesPerSecond = 30
        view.isOpaque = true
        view.backgroundColor = .black
        view.layer.magnificationFilter = .linear
        view.delegate = self
        return true
    }

    func setCover(_ image: UIImage) {
        guard image !== current, let cg = image.cgImage else { return }
        current = image
        guard let tex = texture(cg) else { return }
        from = to ?? tex
        to = tex
        mixStart = CACurrentMediaTime()
    }

    // MTKTextureLoader misreads the xRGB thumbnails ImageIO makes, which turns every cover blue.
    private func texture(_ cg: CGImage) -> MTLTexture? {
        let w = cg.width, h = cg.height
        guard let device,
              let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        let desc = MTLTextureDescriptor.texture2DDescriptor(pixelFormat: .rgba8Unorm, width: w, height: h, mipmapped: false)
        guard let bytes = ctx.data, let tex = device.makeTexture(descriptor: desc) else { return nil }
        tex.replace(region: MTLRegionMake2D(0, 0, w, h), mipmapLevel: 0, withBytes: bytes, bytesPerRow: w * 4)
        return tex
    }

    func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) {}

    func draw(in view: MTKView) {
        let target = CGSize(width: max(1, (view.bounds.width / 12).rounded()), height: max(1, (view.bounds.height / 12).rounded()))
        if view.drawableSize != target { view.drawableSize = target }
        let now = CACurrentMediaTime()
        if playing, last > 0 { clock += min(now - last, 0.1) }
        last = now
        guard let from, let to, let pipeline, let queue,
              let pass = view.currentRenderPassDescriptor, let drawable = view.currentDrawable,
              let buffer = queue.makeCommandBuffer(),
              let enc = buffer.makeRenderCommandEncoder(descriptor: pass) else { return }
        let m = Float(min(1, (now - mixStart) / 1.1))
        let eased = m * m * (3 - 2 * m)
        var u = Uniforms(res: SIMD2(Float(target.width), Float(target.height)), t: Float(clock + 37), mix: eased)
        enc.setRenderPipelineState(pipeline)
        enc.setFragmentBytes(&u, length: MemoryLayout<Uniforms>.stride, index: 0)
        enc.setFragmentTexture(from, index: 0)
        enc.setFragmentTexture(to, index: 1)
        enc.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        enc.endEncoding()
        buffer.present(drawable)
        buffer.commit()
    }

    private struct Uniforms {
        var res: SIMD2<Float>
        var t: Float
        var mix: Float
    }
}
