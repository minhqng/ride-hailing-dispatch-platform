//
//  ToiTripWidget.swift
//  ToiTripWidget
//
//  WidgetKit Live Activity for TỚI: Lock Screen + Dynamic Island.
//  Build into the app extension target only (never the app target).
//

import ActivityKit
import SwiftUI
import WidgetKit

@main
struct ToiTripWidgetBundle: WidgetBundle {
    var body: some Widget {
        ToiTripWidget()
    }
}

struct ToiTripWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TripAttributes.self) { context in
            ToiTripLockScreenView(context: context)
                .activityBackgroundTint(Color.toiInk)
                .activitySystemActionForegroundColor(Color.toiCream)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    HStack(spacing: 7) {
                        ToiWidgetMark(size: 22)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("TỚI")
                                .font(.system(size: 7, weight: .black, design: .rounded))
                                .tracking(1.1)
                                .foregroundStyle(.white.opacity(0.52))
                            Text(context.state.stage.title)
                                .font(.system(size: 11, weight: .bold, design: .rounded))
                                .foregroundStyle(.white)
                                .lineLimit(1)
                                .minimumScaleFactor(0.65)
                        }
                    }
                    .padding(.leading, 4)
                }

                DynamicIslandExpandedRegion(.trailing) {
                    VStack(alignment: .trailing, spacing: 1) {
                        Text(context.state.eta)
                            .font(.system(size: 13, weight: .black, design: .rounded))
                            .monospacedDigit()
                            .foregroundStyle(.white)
                            .lineLimit(1)
                        Text("DỰ KIẾN")
                            .font(.system(size: 7, weight: .bold, design: .rounded))
                            .tracking(0.6)
                            .foregroundStyle(.white.opacity(0.48))
                    }
                    .padding(.horizontal, 9)
                    .padding(.vertical, 6)
                    .background(Color.toiCoral.opacity(0.18), in: Capsule())
                }

                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 7) {
                        VStack(alignment: .leading, spacing: 4) {
                            islandRouteRow(
                                label: "Đón",
                                value: context.state.pickup,
                                dot: .toiOnline
                            )
                            islandRouteRow(
                                label: "Đến",
                                value: context.state.dropoff,
                                dot: .toiCoral
                            )
                        }

                        islandProgress(context.state.progress)

                        HStack(spacing: 6) {
                            Text(context.state.driverName)
                                .font(.system(size: 9, weight: .semibold, design: .rounded))
                                .foregroundStyle(.white.opacity(0.78))
                                .lineLimit(1)
                            Text(context.state.plate)
                                .font(.system(size: 8, weight: .bold, design: .monospaced))
                                .foregroundStyle(.white.opacity(0.62))
                                .padding(.horizontal, 5)
                                .padding(.vertical, 2)
                                .background(.white.opacity(0.1), in: Capsule())
                            Spacer(minLength: 4)
                            Text(context.attributes.fare)
                                .font(.system(size: 10, weight: .black, design: .rounded))
                                .foregroundStyle(.white)
                        }
                    }
                    .padding(.horizontal, 4)
                }
            } compactLeading: {
                Image(systemName: "car.fill")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(Color.toiCoralBright)
            } compactTrailing: {
                Text(context.state.eta)
                    .font(.system(size: 11, weight: .black, design: .rounded))
                    .monospacedDigit()
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            } minimal: {
                ZStack(alignment: .topTrailing) {
                    Image(systemName: "car.fill")
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(.white)
                    Circle()
                        .fill(Color.toiCoralBright)
                        .frame(width: 4, height: 4)
                        .offset(x: 2, y: -2)
                }
            }
            .keylineTint(Color.toiCoral)
        }
    }

    @ViewBuilder
    private func islandRouteRow(label: String, value: String, dot: Color) -> some View {
        HStack(alignment: .top, spacing: 6) {
            Circle()
                .fill(dot)
                .frame(width: 5, height: 5)
                .padding(.top, 3)
            Text(label)
                .font(.system(size: 8, weight: .bold, design: .rounded))
                .foregroundStyle(.white.opacity(0.45))
                .frame(width: 22, alignment: .leading)
            Text(value)
                .font(.system(size: 9, weight: .semibold, design: .rounded))
                .foregroundStyle(.white.opacity(0.86))
                .lineLimit(1)
            Spacer(minLength: 0)
        }
    }

    private func islandProgress(_ progress: Double) -> some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(.white.opacity(0.14))
                Capsule()
                    .fill(Color.toiCoral)
                    .frame(width: max(5, proxy.size.width * CGFloat(min(max(progress, 0), 1))))
            }
        }
        .frame(height: 4)
    }
}

// MARK: - Lock Screen presentation

private struct ToiTripLockScreenView: View {
    let context: ActivityViewContext<TripAttributes>

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 7) {
                ToiWidgetMark(size: 22)
                Text("tới")
                    .font(.system(size: 17, weight: .black, design: .rounded))
                    .tracking(-1)
                    .foregroundStyle(.white)
                Spacer()
                HStack(spacing: 4) {
                    Circle()
                        .fill(context.state.stage == .completed ? Color.toiOnline : Color.toiCoralBright)
                        .frame(width: 5, height: 5)
                    Text("TRỰC TIẾP")
                        .font(.system(size: 8, weight: .black, design: .rounded))
                        .tracking(0.8)
                        .foregroundStyle(.white.opacity(0.58))
                }
            }

            HStack(alignment: .center, spacing: 10) {
                Text(context.state.stage.title)
                    .font(.system(size: 17, weight: .black, design: .rounded))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)

                Spacer(minLength: 4)

                VStack(alignment: .trailing, spacing: 0) {
                    Text(context.state.eta)
                        .font(.system(size: 16, weight: .black, design: .rounded))
                        .monospacedDigit()
                        .foregroundStyle(.white)
                    Text("dự kiến")
                        .font(.system(size: 8, weight: .medium))
                        .foregroundStyle(.white.opacity(0.45))
                }
            }

            VStack(alignment: .leading, spacing: 5) {
                lockScreenRouteRow(
                    label: "Đón",
                    value: context.state.pickup,
                    dot: .toiOnline
                )
                lockScreenRouteRow(
                    label: "Đến",
                    value: context.state.dropoff,
                    dot: .toiCoral
                )
            }

            GeometryReader { proxy in
                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(.white.opacity(0.12))
                    Capsule()
                        .fill(
                            LinearGradient(
                                colors: [.toiCoral, .toiCoralBright],
                                startPoint: .leading,
                                endPoint: .trailing
                            )
                        )
                        .frame(
                            width: max(6, proxy.size.width * CGFloat(min(max(context.state.progress, 0), 1)))
                        )
                }
            }
            .frame(height: 5)

            HStack(spacing: 7) {
                Text(context.state.driverName)
                    .font(.system(size: 10, weight: .semibold, design: .rounded))
                    .foregroundStyle(.white.opacity(0.72))
                Text(context.state.plate)
                    .font(.system(size: 9, weight: .bold, design: .monospaced))
                    .foregroundStyle(.white.opacity(0.62))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 3)
                    .background(.white.opacity(0.1), in: Capsule())

                Spacer(minLength: 4)

                Text(context.attributes.fare)
                    .font(.system(size: 14, weight: .black, design: .rounded))
                    .foregroundStyle(.white)
            }
        }
        .padding(14)
        .containerBackground(for: .widget) {
            LinearGradient(
                colors: [.toiInk, Color(toiHex: 0x1B2136)],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
        }
    }

    @ViewBuilder
    private func lockScreenRouteRow(label: String, value: String, dot: Color) -> some View {
        HStack(alignment: .top, spacing: 7) {
            Circle()
                .fill(dot)
                .frame(width: 6, height: 6)
                .padding(.top, 3)
            Text(label.uppercased())
                .font(.system(size: 8, weight: .bold, design: .rounded))
                .tracking(0.6)
                .foregroundStyle(.white.opacity(0.42))
                .frame(width: 28, alignment: .leading)
            Text(value)
                .font(.system(size: 10, weight: .semibold, design: .rounded))
                .foregroundStyle(.white.opacity(0.84))
                .lineLimit(1)
            Spacer(minLength: 0)
        }
    }
}

// MARK: - Widget-only brand atoms

private struct ToiWidgetMark: View {
    var size: CGFloat

    var body: some View {
        RoundedRectangle(cornerRadius: size * 0.31, style: .continuous)
            .fill(
                LinearGradient(
                    colors: [.toiCoral, .toiInkSoft],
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
                    .padding(size * 0.16)
            }
            .accessibilityHidden(true)
    }
}

private extension Color {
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
    static let toiOnline = Color(toiHex: 0x12B76A)
    static let toiAmber = Color(toiHex: 0xFFC24B)
    static let toiCream = Color(toiHex: 0xF7F4EF)
}
