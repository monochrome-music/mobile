import SwiftUI

extension EnvironmentValues {
    @Entry var glassChrome = false
}

extension View {
    @ViewBuilder func glassCircle(fallback: Color = .clear) -> some View {
        if #available(iOS 26, *), ThemeLook.glass {
            glassEffect(.regular.interactive(), in: .circle)
        } else {
            background(fallback, in: Circle())
        }
    }

    @ViewBuilder func glassCapsule(fallback: Color) -> some View {
        if #available(iOS 26, *), ThemeLook.glass {
            glassEffect(.regular, in: .capsule)
        } else {
            background(fallback, in: Capsule())
        }
    }

    @ViewBuilder func glassPanel(radius: CGFloat, fallback: Color) -> some View {
        if #available(iOS 26, *), ThemeLook.glass {
            glassEffect(.regular, in: .rect(cornerRadius: radius))
        } else {
            background(fallback, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
        }
    }

    @ViewBuilder func sheetBackground() -> some View {
        if #available(iOS 26, *), ThemeLook.glass { self } else { presentationBackground(Mono.raised) }
    }

    @ViewBuilder func sheetChrome() -> some View {
        if #available(iOS 26, *), ThemeLook.glass { self } else { presentationBackground(Mono.raised).presentationCornerRadius(24) }
    }

    @ViewBuilder func sheetBarBackground() -> some View {
        if #available(iOS 26, *), ThemeLook.glass { self } else { toolbarBackground(Mono.raised, for: .navigationBar) }
    }

    func stretchy() -> some View {
        visualEffect { content, proxy in
            let pull = max(proxy.frame(in: .scrollView).minY, 0)
            return content.scaleEffect(1 + pull / max(proxy.size.height, 1), anchor: .bottom)
        }
    }

    func pullGrow(rest: CGFloat) -> some View {
        visualEffect { content, proxy in
            let pull = max(proxy.frame(in: .scrollView).minY - rest, 0)
            return content.scaleEffect(1 + min(pull, 400) / 700, anchor: .bottom)
        }
    }
}

extension View {
    @ViewBuilder func glassField(radius: CGFloat? = nil, fallback: Color = Mono.elevated) -> some View {
        if #available(iOS 26, *), ThemeLook.glass {
            if let radius { glassEffect(.regular.interactive(), in: .rect(cornerRadius: radius)) }
            else { glassEffect(.regular.interactive(), in: .capsule) }
        } else {
            if let radius { background(fallback, in: RoundedRectangle(cornerRadius: radius, style: .continuous)) }
            else { background(fallback, in: Capsule()) }
        }
    }

    @ViewBuilder func glassChip(selected: Bool, on: Color = Mono.text, off: Color = Mono.elevated) -> some View {
        if #available(iOS 26, *), ThemeLook.glass {
            glassEffect(selected ? .regular.tint(on).interactive() : .regular.interactive(), in: .capsule)
        } else {
            background(selected ? on : off, in: Capsule())
        }
    }

    @ViewBuilder func glassCircleToggle(selected: Bool, off: Color = Mono.elevated) -> some View {
        if #available(iOS 26, *), ThemeLook.glass {
            glassEffect(selected ? .regular.interactive() : .identity, in: .circle)
        } else {
            background(selected ? off : .clear, in: Circle())
        }
    }
}

extension View {
    func nativeNav(_ title: LocalizedStringKey, large: Bool = true) -> some View {
        navigationTitle(title)
            .navigationBarTitleDisplayMode(large ? .large : .inline)
            .toolbar(.visible, for: .navigationBar)
            .modifier(SolidBack())
    }
}

private struct SolidBack: ViewModifier {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.isPresented) private var presented

    func body(content: Content) -> some View {
        if #available(iOS 26, *) {
            let solid = !ThemeLook.glass && presented
            content
                .navigationBarBackButtonHidden(solid)
                .toolbar {
                    if solid {
                        ToolbarItem(placement: .topBarLeading) {
                            Button { dismiss() } label: {
                                Image(systemName: "chevron.backward").font(.system(size: 17, weight: .semibold))
                            }
                            .accessibilityLabel("Back")
                        }
                        .sharedBackgroundVisibility(.hidden)
                    }
                }
        } else {
            content
        }
    }
}

extension ToolbarContent {
    @ToolbarContentBuilder func solidWithoutGlass() -> some ToolbarContent {
        if #available(iOS 26, *) {
            sharedBackgroundVisibility(ThemeLook.glass ? .automatic : .hidden)
        } else {
            self
        }
    }
}
