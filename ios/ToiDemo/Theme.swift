//
//  Theme.swift
//  TỚI
//
//  Brand tokens and tiny shared primitives for the demo.
//

import Foundation
import SwiftUI

// MARK: - Palette

extension Color {
    init(toiHex hex: UInt32, opacity: Double = 1) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: opacity
        )
    }

    static let toiInk = Color(toiHex: 0x0E1220)
    static let toiInkSoft = Color(toiHex: 0x1B2136)
    static let toiCoral = Color(toiHex: 0xFF5A36)
    static let toiCoralBright = Color(toiHex: 0xFF8E72)
    static let toiPeach = Color(toiHex: 0xFFE9E2)
    static let toiCream = Color(toiHex: 0xF7F4EF)
    static let toiAmber = Color(toiHex: 0xFFC24B)
    static let toiOnline = Color(toiHex: 0x12B76A)
    static let toiMuted = Color(toiHex: 0x6A6F78)
    static let toiLine = Color(toiHex: 0xE9E2DA)
    static let toiMapBlock = Color(toiHex: 0xEFE8DF)
    static let toiWater = Color(toiHex: 0xCFE2D9)
}

// MARK: - Copy helpers

func toiVND(_ amount: Int) -> String {
    let formatter = NumberFormatter()
    formatter.numberStyle = .decimal
    formatter.groupingSeparator = "."
    formatter.maximumFractionDigits = 0
    formatter.locale = Locale(identifier: "vi_VN")
    let number = formatter.string(from: NSNumber(value: amount)) ?? "\(amount)"
    return number + "đ"
}

func toiDistance(_ kilometers: Double) -> String {
    String(format: "%.1f", kilometers).replacingOccurrences(of: ".", with: ",") + " km"
}

// MARK: - Brand mark

struct ToiLogoMark: View {
    var size: CGFloat = 32

    var body: some View {
        RoundedRectangle(cornerRadius: size * 0.34, style: .continuous)
            .fill(
                LinearGradient(
                    colors: [.toiCoral, .toiInk],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
            )
            .frame(width: size, height: size)
            .overlay(
                Text("t")
                    .font(.system(size: size * 0.62, weight: .black, design: .rounded))
                    .foregroundStyle(.white)
                    .offset(y: -size * 0.03)
            )
            .overlay(alignment: .topTrailing) {
                Circle()
                    .fill(Color.toiAmber)
                    .frame(width: size * 0.16, height: size * 0.16)
                    .padding(.top, size * 0.16)
                    .padding(.trailing, size * 0.16)
            }
            .accessibilityHidden(true)
    }
}

struct ToiWordmark: View {
    var size: CGFloat = 30
    var light: Bool = false

    var body: some View {
        HStack(spacing: size * 0.12) {
            ToiLogoMark(size: size)
            Text("tới")
                .font(.system(size: size * 0.82, weight: .black, design: .rounded))
                .tracking(-1.2)
                .foregroundStyle(light ? Color.white : Color.toiInk)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("TỚI")
    }
}

// MARK: - Surfaces and buttons

struct ToiSheetShape: Shape {
    var radius: CGFloat = 30

    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.minY + radius))
        path.addQuadCurve(
            to: CGPoint(x: rect.minX + radius, y: rect.minY),
            control: CGPoint(x: rect.minX, y: rect.minY)
        )
        path.addLine(to: CGPoint(x: rect.maxX - radius, y: rect.minY))
        path.addQuadCurve(
            to: CGPoint(x: rect.maxX, y: rect.minY + radius),
            control: CGPoint(x: rect.maxX, y: rect.minY)
        )
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
        path.closeSubpath()
        return path
    }
}

struct ToiCard: ViewModifier {
    var padding: CGFloat = 16

    func body(content: Content) -> some View {
        content
            .padding(padding)
            .background(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .fill(Color.white)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .stroke(Color.toiLine, lineWidth: 1)
            )
    }
}

extension View {
    func toiCard(padding: CGFloat = 16) -> some View {
        modifier(ToiCard(padding: padding))
    }
}

struct ToiPrimaryButtonStyle: ButtonStyle {
    var fill: Color = .toiCoral

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 16, weight: .bold, design: .rounded))
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .frame(height: 54)
            .background(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(fill)
            )
            .shadow(color: fill.opacity(0.24), radius: 12, y: 6)
            .opacity(configuration.isPressed ? 0.88 : 1)
            .scaleEffect(configuration.isPressed ? 0.985 : 1)
            .animation(.easeOut(duration: 0.14), value: configuration.isPressed)
    }
}

struct ToiSecondaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 15, weight: .bold, design: .rounded))
            .foregroundStyle(Color.toiInk)
            .frame(maxWidth: .infinity)
            .frame(height: 52)
            .background(
                RoundedRectangle(cornerRadius: 17, style: .continuous)
                    .fill(Color.white)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 17, style: .continuous)
                    .stroke(Color.toiLine, lineWidth: 1)
            )
            .opacity(configuration.isPressed ? 0.75 : 1)
            .scaleEffect(configuration.isPressed ? 0.985 : 1)
            .animation(.easeOut(duration: 0.14), value: configuration.isPressed)
    }
}

// MARK: - Small shared components

struct ToiStatusChip: View {
    var text: String
    var symbol: String
    var tint: Color = .toiCoral

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: symbol)
                .font(.system(size: 11, weight: .bold))
            Text(text)
                .font(.system(size: 12, weight: .bold, design: .rounded))
                .lineLimit(1)
        }
        .foregroundStyle(tint)
        .padding(.horizontal, 11)
        .padding(.vertical, 7)
        .background(tint.opacity(0.12), in: Capsule())
    }
}

struct ToiIconButton: View {
    var symbol: String
    var tint: Color = .toiInk
    var background: Color = .white
    var size: CGFloat = 42
    var accessibilityLabel: String
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: size * 0.43, weight: .semibold))
                .foregroundStyle(tint)
                .frame(width: size, height: size)
                .background(background, in: Circle())
                .overlay(Circle().stroke(Color.toiLine.opacity(0.7), lineWidth: 0.7))
                .shadow(color: Color.toiInk.opacity(0.07), radius: 8, y: 4)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabel)
    }
}

struct ToiSectionLabel: View {
    var text: String

    var body: some View {
        Text(text.uppercased())
            .font(.system(size: 10, weight: .bold, design: .rounded))
            .tracking(1.1)
            .foregroundStyle(Color.toiMuted)
    }
}

struct ToiToast: View {
    var text: String

    var body: some View {
        HStack(spacing: 9) {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 15, weight: .bold))
                .foregroundStyle(Color.toiAmber)
            Text(text)
                .font(.system(size: 13, weight: .semibold, design: .rounded))
                .foregroundStyle(.white)
                .lineLimit(2)
                .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 15)
        .padding(.vertical, 12)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color.toiInk)
                .shadow(color: Color.toiInk.opacity(0.22), radius: 18, y: 8)
        )
        .frame(maxWidth: 340)
    }
}
