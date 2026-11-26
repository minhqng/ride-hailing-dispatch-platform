//
//  ContentView.swift
//  TỚI
//
//  One coherent, local-only ride-hailing demo. Every control does something:
//  navigation, selection, demo-state transitions, or a Vietnamese toast.
//

import SwiftUI

private enum DemoRole: Equatable {
    case rider
    case driver
}

private enum RiderRoute: Equatable {
    case home
    case search
    case confirm
    case matching
    case active
    case complete
}

private enum RiderTab: Equatable {
    case home
    case trips
    case offers
}

private enum DriverTab: Equatable {
    case overview
    case trips
    case income
}

struct ContentView: View {
    @StateObject private var manager = TripManager()
    @State private var role: DemoRole = .rider
    @State private var riderRoute: RiderRoute = .home
    @State private var riderTab: RiderTab = .home
    @State private var driverTab: DriverTab = .overview
    @State private var showProfile = false

    var body: some View {
        ZStack {
            Color.toiCream.ignoresSafeArea()
            screen
                .transition(.opacity)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if showsTabBar {
                ToiTabBar(
                    role: role,
                    riderTab: riderTab,
                    driverTab: driverTab,
                    onRiderTab: { tab in
                        riderTab = tab
                        if riderRoute != .home {
                            go(.home)
                        }
                    },
                    onDriverTab: { tab in
                        driverTab = tab
                        if manager.isOfferPresented {
                            manager.showNotice("Hãy nhận hoặc bỏ qua chuyến mới trước.")
                        } else if manager.hasActiveRide {
                            manager.showNotice("Đang trong chuyến. Hoàn tất chuyến để xem mục khác.")
                        } else if manager.phase == .completed {
                            manager.showNotice("Xem biên lai hoặc nhận chuyến mới để tiếp tục.")
                        }
                    },
                    onCenter: handleCenterAction,
                    onSwitchRole: switchRole
                )
                .padding(.horizontal, 12)
                .padding(.bottom, 4)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .overlay(alignment: .bottom) {
            if let notice = manager.notice {
                ToiToast(text: notice)
                    .padding(.horizontal, 22)
                    .padding(.bottom, showsTabBar ? 96 : 24)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .zIndex(20)
            }
        }
        .animation(.spring(response: 0.4, dampingFraction: 0.86), value: manager.notice)
        .animation(.easeInOut(duration: 0.22), value: riderRoute)
        .animation(.easeInOut(duration: 0.22), value: role)
        .sheet(isPresented: $showProfile) {
            ProfileSheet(
                role: role,
                onSwitchRole: {
                    showProfile = false
                    switchRole()
                },
                onClose: { showProfile = false }
            )
            .presentationDetents([.medium])
            .presentationDragIndicator(.visible)
        }
        .onChange(of: manager.phase) { _, newPhase in
            guard newPhase == .completed else { return }
            if role == .rider, riderRoute == .active {
                go(.complete)
            }
        }
        .onChange(of: role) { _, newRole in
            if newRole == .rider, manager.phase == .completed {
                riderRoute = .complete
            }
        }
        .preferredColorScheme(.light)
    }

    private var showsTabBar: Bool {
        if role == .driver { return true }
        return riderRoute == .home
    }

    @ViewBuilder
    private var screen: some View {
        if role == .rider {
            riderScreen
        } else {
            DriverRootView(
                manager: manager,
                tab: $driverTab,
                onProfile: { showProfile = true }
            )
        }
    }

    @ViewBuilder
    private var riderScreen: some View {
        switch riderRoute {
        case .home:
            switch riderTab {
            case .home:
                RiderHomeView(
                    manager: manager,
                    onSearch: { go(.search) },
                    onPlaceSelected: { place in
                        manager.chooseDestination(place)
                        go(.confirm)
                    },
                    onPromo: { riderTab = .offers },
                    onActiveTrip: {
                        go(manager.phase == .completed ? .complete : .active)
                    },
                    onProfile: { showProfile = true }
                )
            case .trips:
                RiderTripsView(
                    manager: manager,
                    onNewRide: { go(.search) }
                )
            case .offers:
                RiderOffersView(
                    manager: manager,
                    onUseOffer: {
                        manager.applyPromo()
                        riderTab = .home
                        go(.search)
                    }
                )
            }

        case .search:
            DestinationSearchView(
                manager: manager,
                onBack: { go(.home) },
                onSelect: { place in
                    manager.chooseDestination(place)
                    go(.confirm)
                }
            )

        case .confirm:
            BookingConfirmView(
                manager: manager,
                onBack: { go(.search) },
                onBook: { go(.matching) }
            )

        case .matching:
            MatchingView(
                manager: manager,
                onCancelled: { go(.home) },
                onViewTrip: { go(.active) }
            )

        case .active:
            ActiveTripView(
                manager: manager,
                onBack: {
                    manager.showNotice("Chuyến vẫn đang tiếp tục. Mở lại từ thẻ chuyến đang chạy.")
                    go(.home)
                },
                onCancelled: { go(.home) }
            )

        case .complete:
            TripCompleteView(
                manager: manager,
                onFinish: {
                    manager.submitRating()
                    manager.finishTrip()
                    riderTab = .home
                    go(.home)
                },
                onHistory: {
                    manager.submitRating()
                    manager.finishTrip()
                    riderTab = .trips
                    go(.home)
                }
            )
        }
    }

    private func go(_ route: RiderRoute) {
        withAnimation(.easeInOut(duration: 0.24)) {
            riderRoute = route
        }
    }

    private func switchRole() {
        let next: DemoRole = role == .rider ? .driver : .rider
        withAnimation(.spring(response: 0.38, dampingFraction: 0.86)) {
            role = next
        }
        if next == .driver, manager.phase == .idle {
            driverTab = .overview
        }
    }

    private func handleCenterAction() {
        if role == .rider {
            if manager.hasActiveRide {
                go(.active)
            } else if manager.phase == .completed {
                go(.complete)
            } else {
                go(.search)
            }
            return
        }

        switch manager.phase {
        case .idle:
            manager.startOffer()
        case .finding:
            manager.showNotice("Khách đang tìm tài xế. Bạn sẽ nhận được chuyến mới.")
        case .driverAssigned, .arriving:
            manager.showNotice("Tiếp tục đón khách tại điểm hẹn.")
        case .inTrip:
            manager.showNotice("Bạn đang trong chuyến. Hoàn tất để nhận chuyến mới.")
        case .completed:
            manager.resetDemo()
            manager.startOffer()
        }
    }
}

// MARK: - Rider home

private struct RiderHomeView: View {
    @ObservedObject var manager: TripManager
    let onSearch: () -> Void
    let onPlaceSelected: (DemoPlace) -> Void
    let onPromo: () -> Void
    let onActiveTrip: () -> Void
    let onProfile: () -> Void

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .top) {
                StylizedMapView(style: .home, progress: 0)
                    .ignoresSafeArea(edges: .top)

                LinearGradient(
                    colors: [.white.opacity(0.94), .white.opacity(0.45), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 260)
                .ignoresSafeArea(edges: .top)
                .allowsHitTesting(false)

                VStack(spacing: 0) {
                    VStack(spacing: 12) {
                        header
                        searchBar
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 8)

                    HStack {
                        Spacer()
                        ToiIconButton(
                            symbol: "location.fill",
                            tint: .toiCoral,
                            accessibilityLabel: "Về vị trí hiện tại"
                        ) {
                            manager.showNotice("Vị trí hiện tại: Hồ Hoàn Kiếm, Hà Nội.")
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 12)

                    Spacer(minLength: 12)

                    homeSheet
                        .frame(height: min(max(proxy.size.height * 0.55, 332), 462))
                }
            }
        }
    }

    private var header: some View {
        HStack(spacing: 8) {
            ToiWordmark(size: 27)
                .padding(.horizontal, 10)
                .padding(.vertical, 7)
                .background(.white.opacity(0.95), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .shadow(color: Color.toiInk.opacity(0.07), radius: 8, y: 4)

            Spacer(minLength: 4)

            Button {
                manager.showNotice("Bạn đang ở Hà Nội. Vị trí demo: Hồ Hoàn Kiếm.")
            } label: {
                HStack(spacing: 5) {
                    Image(systemName: "mappin.and.ellipse")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(Color.toiCoral)
                    Text("Hà Nội")
                        .font(.system(size: 12, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Image(systemName: "chevron.down")
                        .font(.system(size: 9, weight: .bold))
                        .foregroundStyle(Color.toiMuted)
                }
                .padding(.horizontal, 11)
                .padding(.vertical, 9)
                .background(.white.opacity(0.95), in: Capsule())
                .shadow(color: Color.toiInk.opacity(0.06), radius: 8, y: 4)
            }
            .buttonStyle(.plain)

            Button(action: onProfile) {
                Text("A")
                    .font(.system(size: 15, weight: .black, design: .rounded))
                    .foregroundStyle(.white)
                    .frame(width: 40, height: 40)
                    .background(Color.toiInk, in: Circle())
                    .overlay(Circle().stroke(.white.opacity(0.8), lineWidth: 2))
                    .shadow(color: Color.toiInk.opacity(0.15), radius: 8, y: 4)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Tài khoản của An")
        }
    }

    private var searchBar: some View {
        Button(action: onSearch) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(Color.toiPeach)
                        .frame(width: 40, height: 40)
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 17, weight: .bold))
                        .foregroundStyle(Color.toiCoral)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text("Bạn muốn đi đâu?")
                        .font(.system(size: 15, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("Đặt xe nhanh, tài xế đón trong vài phút")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                        .lineLimit(1)
                }

                Spacer(minLength: 4)

                Image(systemName: "arrow.right")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(Color.toiCoral)
            }
            .padding(11)
            .background(.white, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
            .shadow(color: Color.toiInk.opacity(0.13), radius: 16, y: 8)
        }
        .buttonStyle(.plain)
        .accessibilityHint("Mở màn hình chọn điểm đến")
    }

    private var homeSheet: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 16) {
                Capsule()
                    .fill(Color.toiLine)
                    .frame(width: 42, height: 4)
                    .frame(maxWidth: .infinity)

                HStack(alignment: .top, spacing: 10) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Chào An")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(Color.toiMuted)
                        Text("Đi đâu hôm nay?")
                            .font(.system(size: 27, weight: .black, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                        Text("Tới nơi, đúng hẹn.")
                            .font(.system(size: 12, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiCoral)
                    }

                    Spacer(minLength: 4)

                    Button(action: onPromo) {
                        HStack(spacing: 5) {
                            Image(systemName: "tag.fill")
                                .font(.system(size: 11, weight: .bold))
                            Text("Ưu đãi")
                                .font(.system(size: 11, weight: .bold, design: .rounded))
                        }
                        .foregroundStyle(Color.toiCoral)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 8)
                        .background(Color.toiPeach, in: Capsule())
                    }
                    .buttonStyle(.plain)
                }

                HStack(spacing: 8) {
                    ForEach(DemoData.services) { service in
                        ToiServiceCard(
                            service: service,
                            selected: manager.selectedServiceID == service.id
                        ) {
                            withAnimation(.spring(response: 0.32, dampingFraction: 0.8)) {
                                manager.selectService(id: service.id)
                            }
                        }
                    }
                }

                if manager.hasActiveRide || manager.phase == .completed {
                    activeRideBanner
                }

                promoBanner

                quickPlaces
            }
            .padding(.horizontal, 18)
            .padding(.top, 9)
            .padding(.bottom, 26)
        }
        .background(
            ToiSheetShape(radius: 32)
                .fill(Color.white)
                .shadow(color: Color.toiInk.opacity(0.13), radius: 28, y: -8)
        )
    }

    private var activeRideBanner: some View {
        Button(action: onActiveTrip) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(Color.toiCoral)
                        .frame(width: 40, height: 40)
                    Image(systemName: manager.phase == .completed ? "checkmark" : "car.fill")
                        .font(.system(size: 17, weight: .bold))
                        .foregroundStyle(.white)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(manager.phase == .completed ? "CHUYẾN VỪA HOÀN TẤT" : "CHUYẾN ĐANG CHẠY")
                        .font(.system(size: 9, weight: .bold, design: .rounded))
                        .tracking(0.8)
                        .foregroundStyle(Color.toiCoralBright)
                    Text(manager.statusTitle)
                        .font(.system(size: 14, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                    Text("\(DemoData.driverName) · \(manager.etaLabel)")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.white.opacity(0.68))
                }

                Spacer(minLength: 4)

                Image(systemName: "chevron.right")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(.white.opacity(0.7))
            }
            .padding(14)
            .background(
                LinearGradient(
                    colors: [.toiInk, .toiInkSoft],
                    startPoint: .leading,
                    endPoint: .trailing
                ),
                in: RoundedRectangle(cornerRadius: 20, style: .continuous)
            )
        }
        .buttonStyle(.plain)
    }

    private var promoBanner: some View {
        Button(action: onPromo) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("ƯU ĐÃI HÔM NAY")
                        .font(.system(size: 9, weight: .bold, design: .rounded))
                        .tracking(1.1)
                        .foregroundStyle(.white.opacity(0.7))
                    Text("Giảm 20% chuyến đầu tiên")
                        .font(.system(size: 15, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                    Text("Áp dụng cho Ô tô và Xe máy")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.white.opacity(0.75))
                }

                Spacer(minLength: 4)

                ZStack {
                    Circle()
                        .fill(.white.opacity(0.16))
                        .frame(width: 42, height: 42)
                    Image(systemName: "gift.fill")
                        .font(.system(size: 17, weight: .bold))
                        .foregroundStyle(.white)
                }
            }
            .padding(15)
            .background(
                LinearGradient(
                    colors: [.toiInk, .toiCoral],
                    startPoint: .leading,
                    endPoint: .trailing
                ),
                in: RoundedRectangle(cornerRadius: 22, style: .continuous)
            )
        }
        .buttonStyle(.plain)
    }

    private var quickPlaces: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack {
                ToiSectionLabel(text: "Đến nhanh")
                Spacer()
                Button(action: onSearch) {
                    Text("Xem tất cả")
                        .font(.system(size: 11, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiCoral)
                }
                .buttonStyle(.plain)
            }

            ForEach(DemoData.recentPlaces.prefix(2)) { place in
                Button {
                    onPlaceSelected(place)
                } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "clock.arrow.circlepath")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(Color.toiCoral)
                            .frame(width: 32, height: 32)
                            .background(Color.toiCream, in: Circle())

                        VStack(alignment: .leading, spacing: 1) {
                            Text(place.title)
                                .font(.system(size: 13, weight: .semibold, design: .rounded))
                                .foregroundStyle(Color.toiInk)
                            Text(place.subtitle)
                                .font(.system(size: 10, weight: .medium))
                                .foregroundStyle(Color.toiMuted)
                        }

                        Spacer(minLength: 4)

                        Text(toiDistance(place.distanceKm))
                            .font(.system(size: 10, weight: .semibold, design: .rounded))
                            .foregroundStyle(Color.toiMuted)
                        Image(systemName: "chevron.right")
                            .font(.system(size: 9, weight: .bold))
                            .foregroundStyle(Color.toiLine)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
    }
}

// MARK: - Rider trips

private struct RiderTripsView: View {
    @ObservedObject var manager: TripManager
    let onNewRide: () -> Void

    private var totalSpent: Int {
        manager.history.reduce(0) { $0 + $1.fare }
    }

    var body: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    ToiWordmark(size: 28)
                    Spacer()
                    ToiStatusChip(
                        text: "\(manager.history.count) chuyến",
                        symbol: "clock.arrow.circlepath",
                        tint: .toiCoral
                    )
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text("Chuyến đi của bạn")
                        .font(.system(size: 28, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("Mọi chuyến đi quanh Hà Nội, trong một nơi.")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }

                Button {
                    manager.showNotice("Tổng chi tiêu demo: \(toiVND(totalSpent)).")
                } label: {
                    HStack(alignment: .bottom) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("TỔNG CHI TIÊU")
                                .font(.system(size: 9, weight: .bold, design: .rounded))
                                .tracking(1)
                                .foregroundStyle(.white.opacity(0.65))
                            Text(toiVND(totalSpent))
                                .font(.system(size: 26, weight: .black, design: .rounded))
                                .foregroundStyle(.white)
                        }
                        Spacer()
                        Image(systemName: "chart.line.uptrend.xyaxis")
                            .font(.system(size: 24, weight: .bold))
                            .foregroundStyle(Color.toiCoralBright)
                    }
                    .padding(16)
                    .background(
                        LinearGradient(
                            colors: [.toiInk, .toiInkSoft],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        ),
                        in: RoundedRectangle(cornerRadius: 22, style: .continuous)
                    )
                }
                .buttonStyle(.plain)

                HStack {
                    ToiSectionLabel(text: "Gần đây")
                    Spacer()
                    Button("Đặt chuyến mới", action: onNewRide)
                        .font(.system(size: 11, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiCoral)
                        .buttonStyle(.plain)
                }

                ForEach(manager.history) { ride in
                    Button {
                        manager.showNotice("Đã mở chuyến \(ride.whenLabel): \(ride.pickup) → \(ride.dropoff).")
                    } label: {
                        RideHistoryCard(ride: ride)
                    }
                    .buttonStyle(.plain)
                }

                Button(action: onNewRide) {
                    Label("Đặt chuyến mới", systemImage: "plus")
                }
                .buttonStyle(ToiPrimaryButtonStyle())
                .padding(.top, 4)
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
            .padding(.bottom, 24)
        }
        .background(Color.toiCream.ignoresSafeArea())
    }
}

private struct RideHistoryCard: View {
    let ride: CompletedRide

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Text(ride.whenLabel)
                    .font(.system(size: 11, weight: .semibold, design: .rounded))
                    .foregroundStyle(Color.toiMuted)
                Spacer()
                Text("HOÀN TẤT")
                    .font(.system(size: 8, weight: .bold, design: .rounded))
                    .tracking(0.8)
                    .foregroundStyle(Color.toiOnline)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Color.toiOnline.opacity(0.1), in: Capsule())
            }

            RouteStopsView(
                pickup: ride.pickup,
                dropoff: ride.dropoff,
                compact: true
            )

            Divider()
                .overlay(Color.toiLine)

            HStack(spacing: 8) {
                Image(systemName: "person.crop.circle.fill")
                    .font(.system(size: 20))
                    .foregroundStyle(Color.toiCoral)
                VStack(alignment: .leading, spacing: 1) {
                    Text(ride.driverName)
                        .font(.system(size: 12, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("\(ride.service) · \(ride.whenLabel)")
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }
                Spacer()
                Text(toiVND(ride.fare))
                    .font(.system(size: 15, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
            }
        }
        .toiCard(padding: 15)
    }
}

// MARK: - Rider offers

private struct RiderOffersView: View {
    @ObservedObject var manager: TripManager
    let onUseOffer: () -> Void

    @State private var selectedDetail: String?

    var body: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    ToiWordmark(size: 28)
                    Spacer()
                    ToiStatusChip(
                        text: manager.promoApplied ? "Đã áp dụng" : "TOI20",
                        symbol: "tag.fill",
                        tint: manager.promoApplied ? .toiOnline : .toiCoral
                    )
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text("Ưu đãi")
                        .font(.system(size: 28, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("Đi thêm, tiết kiệm thêm cùng TỚI.")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }

                VStack(alignment: .leading, spacing: 12) {
                    HStack(alignment: .top) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("ƯU ĐÃI CHÀO TỚI")
                                .font(.system(size: 9, weight: .bold, design: .rounded))
                                .tracking(1.1)
                                .foregroundStyle(.white.opacity(0.7))
                            HStack(alignment: .firstTextBaseline, spacing: 5) {
                                Text("20%")
                                    .font(.system(size: 44, weight: .black, design: .rounded))
                                    .foregroundStyle(.white)
                                Text("chuyến Ô tô đầu tiên")
                                    .font(.system(size: 12, weight: .bold, design: .rounded))
                                    .foregroundStyle(.white.opacity(0.9))
                            }
                        }
                        Spacer()
                        Image(systemName: "gift.fill")
                            .font(.system(size: 28, weight: .bold))
                            .foregroundStyle(Color.toiAmber)
                    }

                    Text("Mã TOI20 · Tối đa 30.000đ")
                        .font(.system(size: 11, weight: .semibold, design: .rounded))
                        .foregroundStyle(.white.opacity(0.75))

                    HStack(spacing: 10) {
                        Button {
                            manager.applyPromo()
                        } label: {
                            Text(manager.promoApplied ? "Đã áp dụng" : "Áp dụng mã")
                        }
                        .buttonStyle(ToiSecondaryButtonStyle())

                        Button(action: onUseOffer) {
                            Text("Dùng ngay")
                        }
                        .buttonStyle(ToiPrimaryButtonStyle(fill: .toiCoral))
                    }
                }
                .padding(18)
                .background(
                    LinearGradient(
                        colors: [.toiInk, .toiCoral],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ),
                    in: RoundedRectangle(cornerRadius: 26, style: .continuous)
                )

                ToiSectionLabel(text: "Ưu đãi khác")

                OfferDetailCard(
                    title: "TỚI Xanh",
                    subtitle: "Giảm 10.000đ cho chuyến Xe máy tiếp theo.",
                    badge: "XE MÁY",
                    icon: "leaf.fill",
                    tint: .toiOnline
                ) {
                    selectedDetail = "TỚI Xanh: giảm 10.000đ khi đặt Xe máy."
                }

                OfferDetailCard(
                    title: "Cuối tuần rộn ràng",
                    subtitle: "Giảm 15% tối đa 30.000đ vào thứ Bảy, Chủ nhật.",
                    badge: "CUỐI TUẦN",
                    icon: "sparkles",
                    tint: .toiAmber
                ) {
                    selectedDetail = "Cuối tuần rộn ràng: giảm 15% cho mọi chuyến Ô tô."
                }

                OfferDetailCard(
                    title: "Mời bạn, nhận quà",
                    subtitle: "Bạn và người được mời mỗi người nhận 50.000đ.",
                    badge: "GIỚI THIỆU",
                    icon: "person.2.fill",
                    tint: .toiCoral
                ) {
                    selectedDetail = "Đã tạo lời mời TỚI cho bạn. Chia sẻ trong bản demo đầy đủ."
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
            .padding(.bottom, 24)
        }
        .background(Color.toiCream.ignoresSafeArea())
        .alert("Chi tiết ưu đãi", isPresented: Binding(
            get: { selectedDetail != nil },
            set: { if !$0 { selectedDetail = nil } }
        )) {
            Button("Đóng", role: .cancel) { selectedDetail = nil }
        } message: {
            Text(selectedDetail ?? "")
        }
    }
}

private struct OfferDetailCard: View {
    var title: String
    var subtitle: String
    var badge: String
    var icon: String
    var tint: Color
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 15, style: .continuous)
                        .fill(tint.opacity(0.12))
                        .frame(width: 46, height: 46)
                    Image(systemName: icon)
                        .font(.system(size: 19, weight: .bold))
                        .foregroundStyle(tint)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(badge)
                        .font(.system(size: 8, weight: .bold, design: .rounded))
                        .tracking(0.8)
                        .foregroundStyle(tint)
                    Text(title)
                        .font(.system(size: 14, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text(subtitle)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                        .multilineTextAlignment(.leading)
                }

                Spacer(minLength: 4)

                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(Color.toiLine)
            }
            .toiCard(padding: 13)
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Service card

private struct ToiServiceCard: View {
    let service: ServiceOption
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 5) {
                ZStack {
                    Circle()
                        .fill(selected ? Color.toiCoral : Color.toiCream)
                        .frame(width: 38, height: 38)
                    Image(systemName: service.symbol)
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(selected ? Color.white : Color.toiInk)
                }

                Text(service.title)
                    .font(.system(size: 12, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)

                Text(toiVND(service.baseFare))
                    .font(.system(size: 11, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)

                Text(service.eta)
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundStyle(Color.toiMuted)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(selected ? Color.toiPeach.opacity(0.7) : Color.white)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(selected ? Color.toiCoral : Color.toiLine, lineWidth: selected ? 2 : 1)
            )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : AccessibilityTraits())
    }
}

// MARK: - Shared route + progress primitives

private struct RouteStopsView: View {
    var pickup: String
    var dropoff: String
    var compact: Bool = false

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            VStack(spacing: 0) {
                Circle()
                    .fill(Color.toiOnline)
                    .frame(width: compact ? 8 : 10, height: compact ? 8 : 10)
                    .padding(.top, 5)
                Rectangle()
                    .fill(Color.toiLine)
                    .frame(width: 2, height: compact ? 22 : 28)
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(Color.toiCoral)
                    .frame(width: compact ? 8 : 10, height: compact ? 8 : 10)
                    .padding(.bottom, 3)
            }

            VStack(alignment: .leading, spacing: compact ? 12 : 15) {
                RouteStopText(
                    label: "Điểm đón",
                    value: pickup,
                    compact: compact
                )
                RouteStopText(
                    label: "Điểm đến",
                    value: dropoff,
                    compact: compact
                )
            }

            Spacer(minLength: 0)
        }
    }
}

private struct RouteStopText: View {
    var label: String
    var value: String
    var compact: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(label.uppercased())
                .font(.system(size: 8, weight: .bold, design: .rounded))
                .tracking(0.8)
                .foregroundStyle(Color.toiMuted)
            Text(value)
                .font(.system(size: compact ? 11 : 13, weight: .semibold, design: .rounded))
                .foregroundStyle(Color.toiInk)
                .lineLimit(compact ? 1 : 2)
        }
    }
}

private struct TripProgressView: View {
    var stage: TripStage

    private var stepIndex: Int {
        switch stage {
        case .finding: return 0
        case .driverAssigned: return 0
        case .arriving: return 1
        case .inTrip: return 2
        case .completed: return 3
        }
    }

    private let labels = ["Đón khách", "Đã đến", "Đang đi", "Hoàn tất"]

    var body: some View {
        VStack(spacing: 7) {
            GeometryReader { proxy in
                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(Color.toiLine)
                        .frame(height: 4)
                    Capsule()
                        .fill(Color.toiCoral)
                        .frame(
                            width: max(10, proxy.size.width * CGFloat(stepIndex) / 3),
                            height: 4
                        )
                    HStack(spacing: 0) {
                        ForEach(0..<labels.count, id: \.self) { index in
                            Circle()
                                .fill(index <= stepIndex ? Color.toiCoral : Color.toiLine)
                                .frame(width: index == stepIndex ? 13 : 10, height: index == stepIndex ? 13 : 10)
                                .overlay(
                                    Circle()
                                        .stroke(Color.white, lineWidth: index == stepIndex ? 2 : 0)
                                )
                            if index < labels.count - 1 {
                                Spacer(minLength: 0)
                            }
                        }
                    }
                }
                .frame(height: 14)
                .frame(maxHeight: .infinity, alignment: .center)
            }
            .frame(height: 16)

            HStack(spacing: 0) {
                ForEach(labels, id: \.self) { label in
                    Text(label)
                        .font(.system(size: 8, weight: .semibold, design: .rounded))
                        .foregroundStyle(Color.toiMuted)
                        .frame(maxWidth: .infinity)
                }
            }
        }
        .animation(.spring(response: 0.4, dampingFraction: 0.84), value: stage)
    }
}

// MARK: - Flow header

private struct ToiFlowHeader: View {
    var title: String
    var subtitle: String?
    var onBack: (() -> Void)?

    var body: some View {
        HStack(spacing: 12) {
            if let onBack {
                ToiIconButton(
                    symbol: "chevron.left",
                    accessibilityLabel: "Quay lại",
                    action: onBack
                )
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 20, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                if let subtitle {
                    Text(subtitle)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }
            }

            Spacer(minLength: 0)
        }
    }
}

// MARK: - Destination search

private struct DestinationSearchView: View {
    @ObservedObject var manager: TripManager
    let onBack: () -> Void
    let onSelect: (DemoPlace) -> Void

    @State private var query = ""
    @FocusState private var searchFocused: Bool

    private var trimmedQuery: String {
        query.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var allPlaces: [DemoPlace] {
        DemoData.savedPlaces + DemoData.recentPlaces
    }

    private var filteredPlaces: [DemoPlace] {
        guard !trimmedQuery.isEmpty else { return [] }
        return allPlaces.filter { place in
            place.title.localizedCaseInsensitiveContains(trimmedQuery) ||
                place.subtitle.localizedCaseInsensitiveContains(trimmedQuery)
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            ToiFlowHeader(
                title: "Chọn điểm đến",
                subtitle: "Hà Nội · TỚI đưa bạn tới nơi, đúng hẹn",
                onBack: onBack
            )
            .padding(.horizontal, 16)
            .padding(.top, 10)

            searchField
                .padding(.horizontal, 16)
                .padding(.top, 14)

            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 18) {
                    if trimmedQuery.isEmpty {
                        placeSection(title: "Địa điểm đã lưu", places: DemoData.savedPlaces)
                        placeSection(title: "Gần đây", places: DemoData.recentPlaces)

                        HStack(spacing: 8) {
                            Image(systemName: "mappin.and.ellipse")
                                .font(.system(size: 11, weight: .semibold))
                                .foregroundStyle(Color.toiCoral)
                            Text("Dữ liệu địa điểm demo tại Hà Nội, không cần mạng.")
                                .font(.system(size: 10, weight: .medium))
                                .foregroundStyle(Color.toiMuted)
                        }
                        .padding(.top, 2)
                    } else if filteredPlaces.isEmpty {
                        emptySearch
                    } else {
                        placeSection(title: "Kết quả tìm kiếm", places: filteredPlaces)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 18)
                .padding(.bottom, 30)
            }
        }
        .background(Color.toiCream.ignoresSafeArea())
        .task {
            try? await Task.sleep(nanoseconds: 320_000_000)
            searchFocused = true
        }
    }

    private var searchField: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 16, weight: .bold))
                .foregroundStyle(Color.toiCoral)

            TextField("Nhập điểm đến của bạn", text: $query)
                .font(.system(size: 15, weight: .medium, design: .rounded))
                .foregroundStyle(Color.toiInk)
                .textInputAutocapitalization(.sentences)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .focused($searchFocused)
                .onSubmit {
                    if let first = filteredPlaces.first {
                        onSelect(first)
                    } else if !trimmedQuery.isEmpty {
                        manager.showNotice("Không tìm thấy \"\(trimmedQuery)\".")
                    }
                }

            if !query.isEmpty {
                Button {
                    query = ""
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundStyle(Color.toiMuted)
                        .frame(width: 26, height: 26)
                        .background(Color.toiCream, in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Xoá nội dung tìm kiếm")
            }
        }
        .padding(.horizontal, 14)
        .frame(height: 54)
        .background(Color.white, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(searchFocused ? Color.toiCoral.opacity(0.6) : Color.toiLine, lineWidth: 1.4)
        )
    }

    @ViewBuilder
    private func placeSection(title: String, places: [DemoPlace]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ToiSectionLabel(text: title)
            VStack(spacing: 8) {
                ForEach(places) { place in
                    placeRow(place)
                }
            }
        }
    }

    private func placeRow(_ place: DemoPlace) -> some View {
        Button {
            onSelect(place)
        } label: {
            HStack(spacing: 11) {
                ZStack {
                    Circle()
                        .fill(Color.toiCream)
                        .frame(width: 38, height: 38)
                    Image(systemName: placeIcon(place))
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(Color.toiCoral)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(place.title)
                        .font(.system(size: 13, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text(place.subtitle)
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                        .lineLimit(1)
                }

                Spacer(minLength: 4)

                Text(toiDistance(place.distanceKm))
                    .font(.system(size: 10, weight: .semibold, design: .rounded))
                    .foregroundStyle(Color.toiMuted)
                Image(systemName: "chevron.right")
                    .font(.system(size: 10, weight: .bold))
                    .foregroundStyle(Color.toiLine)
            }
            .padding(.horizontal, 13)
            .padding(.vertical, 10)
            .background(Color.white, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(Color.toiLine.opacity(0.7), lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
    }

    private func placeIcon(_ place: DemoPlace) -> String {
        switch place.id {
        case "saved-home": return "house.fill"
        case "saved-office": return "building.2.fill"
        default: return "clock.arrow.circlepath"
        }
    }

    private var emptySearch: some View {
        VStack(spacing: 8) {
            ZStack {
                Circle()
                    .fill(Color.toiPeach)
                    .frame(width: 54, height: 54)
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 22, weight: .bold))
                    .foregroundStyle(Color.toiCoral)
            }
            Text("Không tìm thấy \"\(trimmedQuery)\"")
                .font(.system(size: 15, weight: .bold, design: .rounded))
                .foregroundStyle(Color.toiInk)
                .multilineTextAlignment(.center)
            Text("Thử tên đường, quận hoặc địa điểm khác ở Hà Nội.")
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(Color.toiMuted)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 34)
    }
}

// MARK: - Booking confirmation

private struct BookingConfirmView: View {
    @ObservedObject var manager: TripManager
    let onBack: () -> Void
    let onBook: () -> Void

    @State private var showPaymentDialog = false

    var body: some View {
        VStack(spacing: 0) {
            ZStack(alignment: .top) {
                StylizedMapView(style: .route, progress: 1)
                    .frame(height: 228)
                    .clipped()

                LinearGradient(
                    colors: [.white.opacity(0.9), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 130)
                .allowsHitTesting(false)

                HStack(spacing: 8) {
                    ToiIconButton(
                        symbol: "chevron.left",
                        accessibilityLabel: "Quay lại",
                        action: onBack
                    )
                    ToiStatusChip(text: "Xác nhận chuyến", symbol: "checkmark.circle.fill", tint: .toiCoral)
                    Spacer(minLength: 4)
                    ToiStatusChip(text: manager.distanceLabel, symbol: "arrow.left.and.right", tint: .toiInk)
                }
                .padding(.horizontal, 16)
                .padding(.top, 10)
            }

            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 16) {
                    Capsule()
                        .fill(Color.toiLine)
                        .frame(width: 42, height: 4)
                        .frame(maxWidth: .infinity)

                    HStack(alignment: .top, spacing: 10) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("Chuyến đi của bạn")
                                .font(.system(size: 26, weight: .black, design: .rounded))
                                .foregroundStyle(Color.toiInk)
                            Text("Chọn dịch vụ và xác nhận đặt xe.")
                                .font(.system(size: 11, weight: .medium))
                                .foregroundStyle(Color.toiMuted)
                        }
                        Spacer(minLength: 4)
                        Button("Sửa điểm đến", action: onBack)
                            .font(.system(size: 11, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiCoral)
                            .buttonStyle(.plain)
                    }

                    HStack(spacing: 8) {
                        ForEach(DemoData.services) { service in
                            ToiServiceCard(
                                service: service,
                                selected: manager.selectedServiceID == service.id
                            ) {
                                withAnimation(.spring(response: 0.3, dampingFraction: 0.8)) {
                                    manager.selectService(id: service.id)
                                }
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: 7) {
                        HStack {
                            ToiSectionLabel(text: "Lộ trình")
                            Spacer()
                            Text("4 phút")
                                .font(.system(size: 10, weight: .bold, design: .rounded))
                                .foregroundStyle(Color.toiMuted)
                        }
                        RouteStopsView(
                            pickup: manager.pickup,
                            dropoff: manager.dropoff
                        )
                    }

                    Button {
                        showPaymentDialog = true
                    } label: {
                        HStack(spacing: 11) {
                            Image(systemName: manager.paymentMethod.symbol)
                                .font(.system(size: 17, weight: .semibold))
                                .foregroundStyle(Color.toiCoral)
                                .frame(width: 38, height: 38)
                                .background(Color.toiCream, in: Circle())
                            VStack(alignment: .leading, spacing: 1) {
                                Text("Phương thức thanh toán")
                                    .font(.system(size: 9, weight: .bold, design: .rounded))
                                    .tracking(0.7)
                                    .foregroundStyle(Color.toiMuted)
                                Text(manager.paymentMethod.rawValue)
                                    .font(.system(size: 13, weight: .bold, design: .rounded))
                                    .foregroundStyle(Color.toiInk)
                            }
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.system(size: 10, weight: .bold))
                                .foregroundStyle(Color.toiLine)
                        }
                        .padding(11)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .stroke(Color.toiLine, lineWidth: 1)
                        )
                    }
                    .buttonStyle(.plain)

                    Button {
                        manager.togglePromo()
                    } label: {
                        HStack(spacing: 11) {
                            Image(systemName: "tag.fill")
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(Color.toiCoral)
                                .frame(width: 38, height: 38)
                                .background(Color.toiCream, in: Circle())
                            VStack(alignment: .leading, spacing: 1) {
                                Text("Ưu đãi")
                                    .font(.system(size: 9, weight: .bold, design: .rounded))
                                    .tracking(0.7)
                                    .foregroundStyle(Color.toiMuted)
                                Text(manager.promoApplied ? "Đã áp dụng 20%" : "Giảm 20% chuyến đầu tiên")
                                    .font(.system(size: 13, weight: .bold, design: .rounded))
                                    .foregroundStyle(Color.toiInk)
                            }
                            Spacer()
                            Image(systemName: manager.promoApplied ? "checkmark.circle.fill" : "chevron.right")
                                .font(.system(size: manager.promoApplied ? 18 : 10, weight: .bold))
                                .foregroundStyle(manager.promoApplied ? Color.toiOnline : Color.toiLine)
                        }
                        .padding(11)
                        .background(
                            manager.promoApplied ? Color.toiOnline.opacity(0.07) : Color.white,
                            in: RoundedRectangle(cornerRadius: 16, style: .continuous)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .stroke(manager.promoApplied ? Color.toiOnline.opacity(0.3) : Color.toiLine, lineWidth: 1)
                        )
                    }
                    .buttonStyle(.plain)

                    fareSummary

                    Text("Giá tạm tính, có thể thay đổi theo lộ trình thực tế. Bản demo không thu tiền.")
                        .font(.system(size: 9, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }
                .padding(.horizontal, 20)
                .padding(.top, 10)
                .padding(.bottom, 22)
            }
            .padding(.top, -22)
            .background(
                ToiSheetShape(radius: 30)
                    .fill(Color.white)
                    .shadow(color: Color.toiInk.opacity(0.12), radius: 24, y: -8)
            )
        }
        .background(Color.toiCream.ignoresSafeArea())
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 9) {
                HStack(alignment: .firstTextBaseline) {
                    Text("Tổng tạm tính")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(Color.toiMuted)
                    Spacer()
                    Text(manager.fareLabel)
                        .font(.system(size: 20, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                }
                Button {
                    manager.bookRide()
                    onBook()
                } label: {
                    Text("Đặt xe · \(manager.fareLabel)")
                }
                .buttonStyle(ToiPrimaryButtonStyle())
            }
            .padding(.horizontal, 20)
            .padding(.top, 10)
            .padding(.bottom, 6)
            .background(
                Color.white
                    .overlay(alignment: .top) {
                        Rectangle()
                            .fill(Color.toiLine)
                            .frame(height: 1)
                    }
            )
        }
        .confirmationDialog(
            "Phương thức thanh toán",
            isPresented: $showPaymentDialog,
            titleVisibility: .visible
        ) {
            ForEach(PaymentMethod.allCases) { method in
                Button(method.rawValue) {
                    manager.setPaymentMethod(method)
                }
            }
            Button("Đóng", role: .cancel) {}
        } message: {
            Text("Chọn cách bạn muốn thanh toán cho chuyến đi.")
        }
    }

    private var fareSummary: some View {
        VStack(spacing: 9) {
            HStack {
                Text("Cước phí \(manager.selectedService.title)")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
                Spacer()
                Text(toiVND(manager.selectedService.baseFare))
                    .font(.system(size: 11, weight: .semibold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
            }

            if manager.promoApplied {
                HStack {
                    Text("Ưu đãi 20%")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiOnline)
                    Spacer()
                    Text("-\(toiVND(manager.selectedService.baseFare - manager.fareAmount))")
                        .font(.system(size: 11, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiOnline)
                }
            }

            Divider()
                .overlay(Color.toiLine)

            HStack {
                Text("Tổng cộng")
                    .font(.system(size: 13, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                Spacer()
                Text(manager.fareLabel)
                    .font(.system(size: 17, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
            }
        }
        .padding(14)
        .background(Color.toiCream, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
    }
}

// MARK: - Matching

private struct MatchingView: View {
    @ObservedObject var manager: TripManager
    let onCancelled: () -> Void
    let onViewTrip: () -> Void

    @State private var showCancelAlert = false

    private var matched: Bool {
        manager.phase == .driverAssigned ||
            manager.phase == .arriving ||
            manager.phase == .inTrip ||
            manager.phase == .completed
    }

    var body: some View {
        GeometryReader { proxy in
            let sheetHeight = min(max(proxy.size.height * 0.48, 342), 430)
            let mapArea = max(150, proxy.size.height - sheetHeight - 80)

            ZStack(alignment: .top) {
                StylizedMapView(
                    style: .route,
                    progress: matched ? 0.28 : 0.06,
                    showDriver: matched
                )
                .ignoresSafeArea(edges: .top)

                LinearGradient(
                    colors: [.white.opacity(0.9), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 170)
                .ignoresSafeArea(edges: .top)
                .allowsHitTesting(false)

                PulsingRings(active: !matched, symbol: matched ? "checkmark" : "car.fill")
                    .position(
                        x: proxy.size.width * 0.62,
                        y: 66 + mapArea * 0.47
                    )
                    .allowsHitTesting(false)

                VStack(spacing: 0) {
                    HStack(spacing: 8) {
                        ToiIconButton(
                            symbol: "chevron.left",
                            accessibilityLabel: "Huỷ tìm chuyến"
                        ) {
                            showCancelAlert = true
                        }
                        ToiStatusChip(
                            text: matched ? "Đã ghép chuyến" : "Đang tìm tài xế",
                            symbol: matched ? "checkmark.circle.fill" : "dot.radiowaves.left.and.right",
                            tint: matched ? .toiOnline : .toiCoral
                        )
                        Spacer(minLength: 4)
                        ToiStatusChip(
                            text: manager.distanceLabel,
                            symbol: "arrow.left.and.right",
                            tint: .toiInk
                        )
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 10)

                    Spacer(minLength: 0)

                    sheet
                        .frame(height: sheetHeight)
                }
            }
        }
        .sensoryFeedback(.success, trigger: manager.phase) { _, newPhase in
            newPhase == .driverAssigned
        }
        .alert("Huỷ chuyến?", isPresented: $showCancelAlert) {
            Button("Tiếp tục", role: .cancel) {}
            Button("Huỷ chuyến", role: .destructive) {
                manager.cancelRide()
                onCancelled()
            }
        } message: {
            Text(
                matched
                    ? "Tài xế đang trên đường tới điểm hẹn. Bạn chắc chắn muốn huỷ?"
                    : "TỚI đang kết nối bạn với tài xế gần nhất. Bạn muốn dừng tìm?"
            )
        }
    }

    private var sheet: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 13) {
                Capsule()
                    .fill(Color.toiLine)
                    .frame(width: 42, height: 4)
                    .frame(maxWidth: .infinity)

                if matched {
                    matchedContent
                        .transition(.scale(scale: 0.94).combined(with: .opacity))
                } else {
                    findingContent
                        .transition(.opacity)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 9)
            .padding(.bottom, 24)
        }
        .background(
            ToiSheetShape(radius: 32)
                .fill(Color.white)
                .shadow(color: Color.toiInk.opacity(0.13), radius: 28, y: -8)
        )
        .animation(.spring(response: 0.58, dampingFraction: 0.72), value: manager.phase)
    }

    private var findingContent: some View {
        VStack(alignment: .leading, spacing: 13) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(Color.toiPeach)
                        .frame(width: 46, height: 46)
                    Image(systemName: "car.fill")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(Color.toiCoral)
                }

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text("Đang tìm tài xế")
                            .font(.system(size: 21, weight: .black, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                        PulsingDots()
                    }
                    Text("Kết nối bạn với tài xế gần nhất trong vài giây.")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }
            }

            RouteStopsView(
                pickup: manager.pickup,
                dropoff: manager.dropoff,
                compact: true
            )

            HStack(spacing: 7) {
                MiniPill(text: manager.distanceLabel, icon: "arrow.left.and.right")
                MiniPill(text: manager.paymentMethod.rawValue, icon: manager.paymentMethod.symbol)
                Spacer(minLength: 0)
                Text(manager.fareLabel)
                    .font(.system(size: 16, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
            }

            Button {
                showCancelAlert = true
            } label: {
                Text("Huỷ chuyến")
            }
            .buttonStyle(ToiSecondaryButtonStyle())

            Text("Ưu đãi và phương thức thanh toán đã được giữ cho chuyến này.")
                .font(.system(size: 9, weight: .medium))
                .foregroundStyle(Color.toiMuted)
        }
    }

    private var matchedContent: some View {
        VStack(alignment: .leading, spacing: 13) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(Color.toiOnline)
                        .frame(width: 48, height: 48)
                    Image(systemName: "checkmark")
                        .font(.system(size: 20, weight: .black))
                        .foregroundStyle(.white)
                }
                .shadow(color: Color.toiOnline.opacity(0.32), radius: 14, y: 6)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Đã tìm thấy tài xế")
                        .font(.system(size: 23, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text(manager.phase == .arriving ? "Tài xế đã đến điểm hẹn." : "Tài xế đang đến điểm hẹn.")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }
            }

            HStack(spacing: 10) {
                ZStack {
                    Circle()
                        .fill(Color.toiPeach)
                        .frame(width: 44, height: 44)
                    Text(DemoData.driverInitials)
                        .font(.system(size: 13, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiCoral)
                }

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 4) {
                        Text(DemoData.driverName)
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                        Image(systemName: "star.fill")
                            .font(.system(size: 9))
                            .foregroundStyle(Color.toiAmber)
                        Text(DemoData.driverRating)
                            .font(.system(size: 10, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                    }
                    Text("\(DemoData.car) · \(manager.etaLabel)")
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }

                Spacer(minLength: 4)

                Text(DemoData.plate)
                    .font(.system(size: 10, weight: .black, design: .monospaced))
                    .foregroundStyle(Color.toiInk)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 5)
                    .background(Color.toiCream, in: Capsule())
            }
            .padding(10)
            .background(Color.toiCream.opacity(0.72), in: RoundedRectangle(cornerRadius: 16, style: .continuous))

            HStack(spacing: 8) {
                Button {
                    onViewTrip()
                } label: {
                    Text("Xem chuyến của tôi")
                }
                .buttonStyle(ToiPrimaryButtonStyle())

                Button {
                    manager.showNotice("Đang gọi tài xế \(DemoData.driverName)…")
                } label: {
                    Image(systemName: "phone.fill")
                        .font(.system(size: 15, weight: .bold))
                        .foregroundStyle(Color.toiCoral)
                        .frame(width: 54, height: 54)
                        .background(Color.toiPeach, in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Gọi tài xế")
            }

            HStack(spacing: 6) {
                Circle()
                    .fill(Color.toiOnline)
                    .frame(width: 6, height: 6)
                Text("Trạng thái trực tiếp đang hiển thị trạng thái chuyến đi.")
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
            }
        }
    }
}

// MARK: - Active trip

private struct ActiveTripView: View {
    @ObservedObject var manager: TripManager
    let onBack: () -> Void
    let onCancelled: () -> Void

    @State private var showCancelAlert = false

    private var stage: TripStage { manager.currentTripStage }

    private var headline: String {
        switch manager.phase {
        case .finding: return "Đang tìm tài xế"
        case .driverAssigned: return "Tài xế đang đến"
        case .arriving: return "Tài xế đã đến"
        case .inTrip: return "Đang di chuyển"
        case .completed: return "Chuyến đã hoàn tất"
        case .idle: return "Chuyến đi"
        }
    }

    private var subtitle: String {
        switch manager.phase {
        case .finding: return "TỚI đang kết nối bạn với tài xế gần nhất."
        case .driverAssigned: return "Tài xế đã nhận chuyến và đang tới điểm hẹn."
        case .arriving: return "Tài xế đang chờ bạn tại Hồ Hoàn Kiếm."
        case .inTrip: return "Bạn đang trên đường tới Lotte Center."
        case .completed: return "Cảm ơn bạn đã đi cùng TỚI."
        case .idle: return "Đặt một chuyến mới để bắt đầu."
        }
    }

    private var primaryTitle: String {
        switch manager.phase {
        case .driverAssigned: return "Tài xế đã đến điểm hẹn"
        case .arriving: return "Đã lên xe · Bắt đầu chuyến"
        case .inTrip: return "Kết thúc chuyến (demo)"
        case .completed: return "Xem đánh giá chuyến đi"
        default: return "Huỷ chuyến"
        }
    }

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .top) {
                StylizedMapView(
                    style: .route,
                    progress: stage.progress,
                    showDriver: manager.phase != .completed
                )
                .ignoresSafeArea(edges: .top)

                LinearGradient(
                    colors: [.white.opacity(0.88), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 170)
                .ignoresSafeArea(edges: .top)
                .allowsHitTesting(false)

                VStack(spacing: 0) {
                    header
                        .padding(.horizontal, 16)
                        .padding(.top, 10)

                    FallbackDynamicIsland(
                        stage: stage,
                        eta: manager.etaLabel,
                        pickup: manager.pickup,
                        dropoff: manager.dropoff,
                        driverName: DemoData.driverName,
                        plate: DemoData.plate,
                        progress: stage.progress,
                        fare: manager.fareLabel
                    )
                    .padding(.top, 10)

                    Spacer(minLength: 8)

                    tripSheet
                        .frame(height: min(max(proxy.size.height * 0.56, 350), 510))
                }
            }
        }
        .confirmationDialog(
            "Huỷ chuyến?",
            isPresented: $showCancelAlert,
            titleVisibility: .visible
        ) {
            Button("Giữ chuyến", role: .cancel) {}
            Button("Huỷ chuyến", role: .destructive) {
                manager.cancelRide()
                onCancelled()
            }
        } message: {
            Text(
                manager.phase == .inTrip
                    ? "Bạn đang trên đường tới điểm đến. Chuyến demo sẽ kết thúc ngay lập tức."
                    : "Tài xế đang trên đường tới. Bạn chắc chắn muốn huỷ chuyến?"
            )
        }
    }

    private var header: some View {
        HStack(spacing: 8) {
            ToiIconButton(
                symbol: "chevron.left",
                accessibilityLabel: "Quay lại trang chủ",
                action: onBack
            )

            ToiStatusChip(
                text: manager.statusTitle,
                symbol: stage.symbolName,
                tint: manager.phase == .arriving ? .toiOnline : .toiCoral
            )

            Spacer(minLength: 4)

            Button {
                if manager.liveActivityActive {
                    manager.showNotice("Trạng thái trực tiếp đang hiển thị trên màn hình khoá.")
                } else {
                    manager.startLiveActivity(stage: stage)
                }
            } label: {
                HStack(spacing: 5) {
                    Circle()
                        .fill(manager.liveActivityActive ? Color.toiOnline : Color.toiMuted)
                        .frame(width: 6, height: 6)
                    Text("TRỰC TIẾP")
                        .font(.system(size: 9, weight: .black, design: .rounded))
                        .tracking(0.7)
                        .foregroundStyle(manager.liveActivityActive ? Color.toiOnline : Color.toiMuted)
                }
                .padding(.horizontal, 9)
                .padding(.vertical, 8)
                .background(.white.opacity(0.94), in: Capsule())
                .shadow(color: Color.toiInk.opacity(0.06), radius: 6, y: 3)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Trạng thái trực tiếp")
        }
    }

    private var tripSheet: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 13) {
                Capsule()
                    .fill(Color.toiLine)
                    .frame(width: 42, height: 4)
                    .frame(maxWidth: .infinity)

                VStack(alignment: .leading, spacing: 2) {
                    Text(headline)
                        .font(.system(size: 24, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text(subtitle)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }

                DriverCard(
                    onCall: {
                        manager.showNotice("Đang gọi tài xế \(DemoData.driverName)…")
                    },
                    onMessage: {
                        manager.showNotice("Đã mở trò chuyện với tài xế.")
                    }
                )

                TripProgressView(stage: stage)

                RouteStopsView(
                    pickup: manager.pickup,
                    dropoff: manager.dropoff,
                    compact: true
                )

                HStack(spacing: 8) {
                    MiniPill(text: manager.paymentMethod.rawValue, icon: manager.paymentMethod.symbol)
                    MiniPill(text: manager.distanceLabel, icon: "arrow.left.and.right")
                    Spacer(minLength: 0)
                    Text(manager.fareLabel)
                        .font(.system(size: 18, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                }

                if manager.phase != .completed {
                    Button {
                        primaryAction()
                    } label: {
                        Text(primaryTitle)
                    }
                    .buttonStyle(ToiPrimaryButtonStyle())
                }

                HStack {
                    Button {
                        showCancelAlert = true
                    } label: {
                        Text("Huỷ chuyến")
                            .font(.system(size: 11, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiCoral)
                    }
                    .buttonStyle(.plain)

                    Spacer()

                    Text("Bản xem trước Dynamic Island ở phía trên.")
                        .font(.system(size: 9, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 9)
            .padding(.bottom, 22)
        }
        .background(
            ToiSheetShape(radius: 32)
                .fill(Color.white)
                .shadow(color: Color.toiInk.opacity(0.13), radius: 28, y: -8)
        )
    }

    private func primaryAction() {
        switch manager.phase {
        case .driverAssigned:
            manager.arriveAtPickup()
        case .arriving:
            manager.startTrip()
        case .inTrip:
            manager.completeTrip()
        case .completed:
            manager.showNotice("Chuyến đã hoàn tất. Đang mở đánh giá…")
        case .finding:
            showCancelAlert = true
        case .idle:
            onBack()
        }
    }
}

// MARK: - Completion + rating

private struct TripCompleteView: View {
    @ObservedObject var manager: TripManager
    let onFinish: () -> Void
    let onHistory: () -> Void

    @State private var appeared = false

    private let tipOptions = [5_000, 10_000, 20_000]

    private var ratingLabel: String {
        switch manager.rating {
        case 5: return "Tuyệt vời! Cảm ơn bạn."
        case 4: return "Rất tốt"
        case 3: return "Ổn"
        case 2: return "Cần cải thiện"
        default: return "Rất tiếc vì trải nghiệm này"
        }
    }

    var body: some View {
        ScrollView(showsIndicators: false) {
            VStack(spacing: 15) {
                HStack {
                    ToiIconButton(
                        symbol: "xmark",
                        accessibilityLabel: "Đóng",
                        action: onFinish
                    )
                    Spacer()
                    ToiWordmark(size: 25)
                    Spacer()
                    Color.clear.frame(width: 42, height: 42)
                }

                VStack(spacing: 6) {
                    ZStack {
                        Circle()
                            .fill(Color.toiOnline.opacity(0.12))
                            .frame(width: 74, height: 74)
                        Circle()
                            .fill(Color.toiOnline)
                            .frame(width: 52, height: 52)
                        Image(systemName: "checkmark")
                            .font(.system(size: 23, weight: .black))
                            .foregroundStyle(.white)
                    }
                    .scaleEffect(appeared ? 1 : 0.55)
                    .opacity(appeared ? 1 : 0)

                    Text("Cảm ơn bạn đã đi cùng TỚI")
                        .font(.system(size: 22, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                        .multilineTextAlignment(.center)
                    Text("Chuyến đi đã hoàn tất")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                    Text(manager.fareLabel)
                        .font(.system(size: 36, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                        .padding(.top, 1)
                }
                .padding(.top, 2)

                receiptCard
                ratingCard
                tipCard

                Button(action: onFinish) {
                    Text("Gửi đánh giá & hoàn tất")
                }
                .buttonStyle(ToiPrimaryButtonStyle())

                Button(action: onHistory) {
                    Text("Xem lại chuyến")
                }
                .buttonStyle(ToiSecondaryButtonStyle())

                Text("Đánh giá và tiền tip chỉ là mô phỏng trong bản demo.")
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
                    .multilineTextAlignment(.center)
                    .padding(.bottom, 6)
            }
            .padding(.horizontal, 20)
            .padding(.top, 10)
            .padding(.bottom, 20)
        }
        .background(Color.toiCream.ignoresSafeArea())
        .onAppear {
            withAnimation(.spring(response: 0.55, dampingFraction: 0.7)) {
                appeared = true
            }
        }
    }

    private var receiptCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Biên lai")
                    .font(.system(size: 13, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                Spacer()
                Text("TỚI · \(manager.selectedService.title)")
                    .font(.system(size: 9, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiCoral)
            }

            Divider().overlay(Color.toiLine)

            ReceiptRow(label: "Tài xế", value: DemoData.driverName)
            ReceiptRow(label: "Xe", value: DemoData.car)
            ReceiptRow(label: "Biển số", value: DemoData.plate)
            ReceiptRow(label: "Thanh toán", value: manager.paymentMethod.rawValue)
            ReceiptRow(label: "Khoảng cách", value: manager.distanceLabel)

            RouteStopsView(
                pickup: manager.pickup,
                dropoff: manager.dropoff,
                compact: true
            )
            .padding(.top, 2)

            Divider().overlay(Color.toiLine)

            HStack {
                Text("Tổng cộng")
                    .font(.system(size: 13, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                Spacer()
                Text(manager.fareLabel)
                    .font(.system(size: 18, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
            }
        }
        .toiCard(padding: 15)
    }

    private var ratingCard: some View {
        VStack(alignment: .leading, spacing: 5) {
            Text("Đánh giá tài xế")
                .font(.system(size: 15, weight: .bold, design: .rounded))
                .foregroundStyle(Color.toiInk)
            Text("Bạn thấy chuyến đi thế nào?")
                .font(.system(size: 10, weight: .medium))
                .foregroundStyle(Color.toiMuted)

            HStack(spacing: 4) {
                ForEach(0..<5, id: \.self) { index in
                    Button {
                        withAnimation(.spring(response: 0.25, dampingFraction: 0.7)) {
                            manager.rating = index + 1
                        }
                    } label: {
                        Image(systemName: "star.fill")
                            .font(.system(size: 27, weight: .bold))
                            .foregroundStyle(index < manager.rating ? Color.toiAmber : Color.toiLine)
                            .frame(width: 42, height: 42)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Đánh giá \(index + 1) sao")
                }
            }
            .padding(.top, 2)

            Text(ratingLabel)
                .font(.system(size: 11, weight: .bold, design: .rounded))
                .foregroundStyle(manager.rating >= 4 ? Color.toiOnline : Color.toiMuted)

            TextField("Góp ý thêm (không bắt buộc)", text: $manager.reviewText)
                .font(.system(size: 12, weight: .medium, design: .rounded))
                .foregroundStyle(Color.toiInk)
                .padding(.horizontal, 12)
                .frame(height: 42)
                .background(Color.toiCream, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .padding(.top, 6)
        }
        .toiCard(padding: 14)
    }

    private var tipCard: some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack {
                Text("Tip cho tài xế")
                    .font(.system(size: 13, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                Spacer()
                if manager.tip > 0 {
                    Text("+\(toiVND(manager.tip))")
                        .font(.system(size: 12, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiCoral)
                }
            }
            Text("Tuỳ chọn, gửi trực tiếp cho tài xế.")
                .font(.system(size: 10, weight: .medium))
                .foregroundStyle(Color.toiMuted)

            HStack(spacing: 8) {
                ForEach(tipOptions, id: \.self) { amount in
                    let selected = manager.tip == amount
                    Button {
                        withAnimation(.spring(response: 0.28, dampingFraction: 0.82)) {
                            manager.setTip(selected ? 0 : amount)
                        }
                    } label: {
                        Text(toiVND(amount))
                            .font(.system(size: 12, weight: .bold, design: .rounded))
                            .foregroundStyle(selected ? Color.toiCoral : Color.toiInk)
                            .frame(maxWidth: .infinity)
                            .frame(height: 38)
                            .background(
                                selected ? Color.toiPeach : Color.toiCream,
                                in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .stroke(selected ? Color.toiCoral : Color.toiLine, lineWidth: selected ? 2 : 1)
                            )
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.top, 5)
        }
        .toiCard(padding: 14)
    }
}

private struct ReceiptRow: View {
    var label: String
    var value: String

    var body: some View {
        HStack {
            Text(label)
                .font(.system(size: 10, weight: .medium))
                .foregroundStyle(Color.toiMuted)
            Spacer()
            Text(value)
                .font(.system(size: 11, weight: .semibold, design: .rounded))
                .foregroundStyle(Color.toiInk)
                .multilineTextAlignment(.trailing)
        }
    }
}

// MARK: - Driver root

private struct DriverRootView: View {
    @ObservedObject var manager: TripManager
    @Binding var tab: DriverTab
    let onProfile: () -> Void

    var body: some View {
        Group {
            if manager.isOfferPresented {
                DriverOfferView(manager: manager)
            } else if manager.phase == .driverAssigned || manager.phase == .arriving {
                DriverPickupView(manager: manager)
            } else if manager.phase == .inTrip {
                DriverInTripView(manager: manager)
            } else if manager.phase == .completed {
                DriverReceiptView(
                    manager: manager,
                    onNewOffer: {
                        manager.resetDemo()
                        manager.startOffer()
                    },
                    onOverview: {
                        manager.resetDemo()
                        tab = .overview
                    },
                    onIncome: {
                        manager.resetDemo()
                        tab = .income
                    }
                )
            } else {
                switch tab {
                case .overview:
                    DriverOverviewView(
                        manager: manager,
                        onFind: findRide,
                        onTrips: { tab = .trips },
                        onIncome: { tab = .income },
                        onProfile: onProfile
                    )
                case .trips:
                    DriverTripsView(
                        manager: manager,
                        onFind: findRide
                    )
                case .income:
                    DriverIncomeView(
                        manager: manager,
                        onTrips: { tab = .trips }
                    )
                }
            }
        }
    }

    private func findRide() {
        switch manager.phase {
        case .idle:
            manager.startOffer()
        case .finding:
            manager.showNotice("Khách đang tìm tài xế. Hãy chờ chuyến mới.")
        case .completed:
            manager.resetDemo()
            manager.startOffer()
        default:
            manager.showNotice("Tiếp tục hoàn tất chuyến hiện tại trước khi nhận chuyến mới.")
        }
    }
}

// MARK: - Driver overview

private struct DriverOverviewView: View {
    @ObservedObject var manager: TripManager
    let onFind: () -> Void
    let onTrips: () -> Void
    let onIncome: () -> Void
    let onProfile: () -> Void

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .top) {
                StylizedMapView(style: .home, progress: 0)
                    .ignoresSafeArea(edges: .top)

                LinearGradient(
                    colors: [.white.opacity(0.94), .white.opacity(0.4), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 260)
                .ignoresSafeArea(edges: .top)
                .allowsHitTesting(false)

                VStack(spacing: 0) {
                    HStack {
                        ToiWordmark(size: 27)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 7)
                            .background(.white.opacity(0.95), in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                            .shadow(color: Color.toiInk.opacity(0.07), radius: 8, y: 4)

                        Spacer()

                        ToiStatusChip(
                            text: manager.driverOnline ? "Đang trực tuyến" : "Ngoại tuyến",
                            symbol: "circle.fill",
                            tint: manager.driverOnline ? .toiOnline : .toiMuted
                        )

                        Button(action: onProfile) {
                            Text("M")
                                .font(.system(size: 15, weight: .black, design: .rounded))
                                .foregroundStyle(.white)
                                .frame(width: 40, height: 40)
                                .background(Color.toiInk, in: Circle())
                                .overlay(Circle().stroke(.white.opacity(0.8), lineWidth: 2))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Hồ sơ tài xế Minh")
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 10)

                    Spacer(minLength: 12)

                    sheet
                        .frame(height: min(max(proxy.size.height * 0.57, 350), 478))
                }
            }
        }
    }

    private var sheet: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 15) {
                Capsule()
                    .fill(Color.toiLine)
                    .frame(width: 42, height: 4)
                    .frame(maxWidth: .infinity)

                Toggle(
                    isOn: Binding(
                        get: { manager.driverOnline },
                        set: { _ in manager.toggleOnline() }
                    )
                ) {
                    HStack(spacing: 9) {
                        Circle()
                            .fill(manager.driverOnline ? Color.toiOnline : Color.toiMuted)
                            .frame(width: 9, height: 9)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(manager.driverOnline ? "Đang trực tuyến" : "Ngoại tuyến")
                                .font(.system(size: 13, weight: .bold, design: .rounded))
                                .foregroundStyle(Color.toiInk)
                            Text(manager.driverOnline ? "Sẵn sàng nhận chuyến quanh Hà Nội" : "Bật để bắt đầu nhận chuyến")
                                .font(.system(size: 10, weight: .medium))
                                .foregroundStyle(Color.toiMuted)
                        }
                    }
                }
                .tint(Color.toiOnline)
                .padding(12)
                .background(Color.toiCream, in: RoundedRectangle(cornerRadius: 16, style: .continuous))

                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Xin chào, Minh")
                            .font(.system(size: 26, weight: .black, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                        Text("Hôm nay bạn muốn chạy ở đâu?")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(Color.toiMuted)
                    }
                    Spacer()
                    ToiStatusChip(text: "4.9 ★", symbol: "star.fill", tint: .toiAmber)
                }

                HStack(spacing: 8) {
                    DriverMetricCard(
                        icon: "banknote.fill",
                        value: toiVND(manager.incomeToday),
                        label: "Thu nhập",
                        tint: .toiOnline,
                        action: onIncome
                    )
                    DriverMetricCard(
                        icon: "car.fill",
                        value: "\(manager.tripsToday)",
                        label: "Chuyến",
                        tint: .toiCoral,
                        action: onTrips
                    )
                    DriverMetricCard(
                        icon: "star.fill",
                        value: "4.9",
                        label: "Đánh giá",
                        tint: .toiAmber,
                        action: {
                            manager.showNotice("Đánh giá hiện tại của bạn là 4.9 sao.")
                        }
                    )
                }

                Button(action: onFind) {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(heroCopy.eyebrow)
                                .font(.system(size: 9, weight: .bold, design: .rounded))
                                .tracking(0.9)
                                .foregroundStyle(Color.toiCoralBright)
                            Text(heroCopy.title)
                                .font(.system(size: 15, weight: .bold, design: .rounded))
                                .foregroundStyle(.white)
                            Text(heroCopy.subtitle)
                                .font(.system(size: 10, weight: .medium))
                                .foregroundStyle(.white.opacity(0.7))
                        }
                        Spacer(minLength: 6)
                        ZStack {
                            Circle()
                                .fill(Color.toiCoralBright)
                                .frame(width: 42, height: 42)
                            Image(systemName: heroCopy.symbol)
                                .font(.system(size: 17, weight: .bold))
                                .foregroundStyle(Color.toiInk)
                        }
                    }
                    .padding(15)
                    .background(
                        LinearGradient(
                            colors: [.toiInk, .toiInkSoft],
                            startPoint: .leading,
                            endPoint: .trailing
                        ),
                        in: RoundedRectangle(cornerRadius: 22, style: .continuous)
                    )
                }
                .buttonStyle(.plain)

                Text("Chuyến mới sẽ xuất hiện trong tab Tài xế. Bản demo không gửi dữ liệu ra ngoài.")
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
            }
            .padding(.horizontal, 18)
            .padding(.top, 9)
            .padding(.bottom, 24)
        }
        .background(
            ToiSheetShape(radius: 32)
                .fill(Color.white)
                .shadow(color: Color.toiInk.opacity(0.13), radius: 28, y: -8)
        )
    }

    private var heroCopy: (eyebrow: String, title: String, subtitle: String, symbol: String) {
        switch manager.phase {
        case .idle:
            return (
                "CHUYẾN MỚI",
                "Tìm chuyến gần bạn",
                "Bạn đang ở Hồ Hoàn Kiếm, Hà Nội",
                "location.fill"
            )
        case .finding:
            return (
                "ĐANG KẾT NỐI",
                "Khách đang tìm tài xế",
                "Vui lòng chờ trong giây lát",
                "dot.radiowaves.left.and.right"
            )
        case .driverAssigned:
            return (
                "ĐÓN KHÁCH",
                "Đón khách tại Hồ Hoàn Kiếm",
                "\(manager.selectedService.title) · \(manager.fareLabel)",
                "car.fill"
            )
        case .arriving:
            return (
                "ĐÃ ĐẾN ĐIỂM ĐÓN",
                "Đã đến Hồ Hoàn Kiếm",
                "Bấm để bắt đầu chuyến",
                "checkmark.circle.fill"
            )
        case .inTrip:
            return (
                "ĐANG CHỞ KHÁCH",
                "Đến Lotte Center",
                "Còn \(manager.distanceLabel) · \(manager.paymentMethod.rawValue)",
                "flag.checkered"
            )
        case .completed:
            return (
                "CHUYẾN VỪA HOÀN TẤT",
                "Sẵn sàng cho chuyến mới",
                "Nhận chuyến tiếp theo để tiếp tục thu nhập",
                "checkmark"
            )
        }
    }
}

private struct DriverMetricCard: View {
    var icon: String
    var value: String
    var label: String
    var tint: Color
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                Image(systemName: icon)
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(tint)
                Text(value)
                    .font(.system(size: 13, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                    .lineLimit(1)
                    .minimumScaleFactor(0.65)
                Text(label)
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(10)
            .background(Color.white, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 15, style: .continuous)
                    .stroke(Color.toiLine, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Driver offer

private struct DriverOfferView: View {
    @ObservedObject var manager: TripManager

    var body: some View {
        VStack(spacing: 0) {
            ZStack(alignment: .top) {
                StylizedMapView(style: .route, progress: 0.12)
                    .frame(height: 224)
                    .clipped()

                LinearGradient(
                    colors: [.white.opacity(0.9), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 124)
                .allowsHitTesting(false)

                HStack(spacing: 8) {
                    ToiIconButton(
                        symbol: "chevron.left",
                        accessibilityLabel: "Bỏ qua chuyến",
                        action: { manager.declineOffer() }
                    )
                    ToiStatusChip(text: "Chuyến mới", symbol: "car.fill", tint: .toiCoral)
                    Spacer(minLength: 4)
                    ToiStatusChip(
                        text: "Cách 2,4 km",
                        symbol: "location.fill",
                        tint: .toiInk
                    )
                }
                .padding(.horizontal, 16)
                .padding(.top, 10)
            }

            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 14) {
                    Capsule()
                        .fill(Color.toiLine)
                        .frame(width: 42, height: 4)
                        .frame(maxWidth: .infinity)

                    HStack(alignment: .center, spacing: 12) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("Chuyến mới")
                                .font(.system(size: 26, weight: .black, design: .rounded))
                                .foregroundStyle(Color.toiInk)
                            Text("\(manager.selectedService.title) · \(manager.distanceLabel)")
                                .font(.system(size: 11, weight: .medium))
                                .foregroundStyle(Color.toiMuted)
                        }
                        Spacer(minLength: 4)
                        countdownRing
                    }

                    HStack(alignment: .firstTextBaseline) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Thu nhập ước tính")
                                .font(.system(size: 9, weight: .bold, design: .rounded))
                                .tracking(0.7)
                                .foregroundStyle(Color.toiMuted)
                            Text(manager.fareLabel)
                                .font(.system(size: 30, weight: .black, design: .rounded))
                                .foregroundStyle(Color.toiInk)
                        }
                        Spacer()
                        MiniPill(text: "3 phút", icon: "clock.fill")
                        MiniPill(text: manager.paymentMethod.rawValue, icon: manager.paymentMethod.symbol)
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("Thời gian nhận chuyến")
                                .font(.system(size: 9, weight: .semibold))
                                .foregroundStyle(Color.toiMuted)
                            Spacer()
                            Text(
                                manager.offerSecondsLeft > 0
                                    ? "Còn \(manager.offerSecondsLeft) giây"
                                    : "Hết thời gian"
                            )
                            .font(.system(size: 10, weight: .bold, design: .rounded))
                            .foregroundStyle(manager.offerSecondsLeft > 0 ? Color.toiCoral : Color.toiMuted)
                        }

                        GeometryReader { proxy in
                            ZStack(alignment: .leading) {
                                Capsule()
                                    .fill(Color.toiLine)
                                Capsule()
                                    .fill(manager.offerSecondsLeft > 0 ? Color.toiAmber : Color.toiLine)
                                    .frame(
                                        width: proxy.size.width * CGFloat(manager.offerSecondsLeft) / 15
                                    )
                            }
                        }
                        .frame(height: 5)
                    }
                    .animation(.linear(duration: 0.85), value: manager.offerSecondsLeft)

                    RouteStopsView(
                        pickup: manager.pickup,
                        dropoff: manager.dropoff,
                        compact: true
                    )
                    .padding(12)
                    .background(Color.toiCream, in: RoundedRectangle(cornerRadius: 16, style: .continuous))

                    RiderContactCard(
                        payment: manager.paymentMethod.rawValue,
                        onCall: { manager.showNotice("Đang gọi khách (demo).") },
                        onMessage: { manager.showNotice("Đã mở trò chuyện với khách (demo).") }
                    )

                    Text("Chuyến mẫu cho tài xế Minh. Bạn vẫn có thể nhận chuyến sau khi hết thời gian trong bản demo.")
                        .font(.system(size: 9, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }
                .padding(.horizontal, 20)
                .padding(.top, 10)
                .padding(.bottom, 20)
            }
            .padding(.top, -22)
            .background(
                ToiSheetShape(radius: 30)
                    .fill(Color.white)
                    .shadow(color: Color.toiInk.opacity(0.12), radius: 24, y: -8)
            )
        }
        .background(Color.toiCream.ignoresSafeArea())
        .safeAreaInset(edge: .bottom, spacing: 0) {
            HStack(spacing: 10) {
                Button {
                    manager.declineOffer()
                } label: {
                    Text("Bỏ qua")
                }
                .buttonStyle(ToiSecondaryButtonStyle())

                Button {
                    manager.acceptOffer()
                } label: {
                    Text("Nhận chuyến")
                }
                .buttonStyle(ToiPrimaryButtonStyle())
            }
            .padding(.horizontal, 20)
            .padding(.top, 9)
            .padding(.bottom, 6)
            .background(Color.white)
        }
    }

    private var countdownRing: some View {
        ZStack {
            Circle()
                .stroke(Color.toiLine, lineWidth: 6)
            Circle()
                .trim(from: 0, to: CGFloat(manager.offerSecondsLeft) / 15)
                .stroke(
                    manager.offerSecondsLeft > 0 ? Color.toiCoral : Color.toiMuted,
                    style: StrokeStyle(lineWidth: 6, lineCap: .round)
                )
                .rotationEffect(.degrees(-90))
                .animation(.linear(duration: 0.85), value: manager.offerSecondsLeft)
            VStack(spacing: 0) {
                Text(manager.offerSecondsLeft > 0 ? "\(manager.offerSecondsLeft)" : "0")
                    .font(.system(size: 19, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                    .monospacedDigit()
                Text("giây")
                    .font(.system(size: 7, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiMuted)
            }
        }
        .frame(width: 62, height: 62)
    }
}

// MARK: - Driver pickup

private struct DriverPickupView: View {
    @ObservedObject var manager: TripManager

    private var arrived: Bool { manager.phase == .arriving }
    private var stage: TripStage { manager.currentTripStage }

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .top) {
                StylizedMapView(
                    style: .route,
                    progress: arrived ? 0.48 : 0.32,
                    showDriver: true
                )
                .ignoresSafeArea(edges: .top)

                LinearGradient(
                    colors: [.white.opacity(0.9), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 150)
                .ignoresSafeArea(edges: .top)
                .allowsHitTesting(false)

                VStack(spacing: 0) {
                    HStack(spacing: 8) {
                        ToiStatusChip(
                            text: arrived ? "Đã đến điểm đón" : "Đang đến điểm đón",
                            symbol: arrived ? "checkmark.circle.fill" : "car.fill",
                            tint: arrived ? .toiOnline : .toiCoral
                        )
                        Spacer(minLength: 4)
                        ToiStatusChip(
                            text: manager.fareLabel,
                            symbol: "banknote.fill",
                            tint: .toiInk
                        )
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 10)

                    Spacer(minLength: 8)

                    sheet
                        .frame(height: min(max(proxy.size.height * 0.55, 350), 500))
                }
            }
        }
    }

    private var sheet: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 13) {
                Capsule()
                    .fill(Color.toiLine)
                    .frame(width: 42, height: 4)
                    .frame(maxWidth: .infinity)

                VStack(alignment: .leading, spacing: 2) {
                    Text(arrived ? "Đã đến điểm đón" : "Đang đến điểm đón")
                        .font(.system(size: 24, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text(
                        arrived
                            ? "Khách đang ra — sẵn sàng bắt đầu chuyến."
                            : "Cách khách 2,4 km · \(manager.selectedService.title)"
                    )
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
                }

                TripProgressView(stage: stage)

                RouteStopsView(
                    pickup: manager.pickup,
                    dropoff: manager.dropoff,
                    compact: true
                )

                RiderContactCard(
                    payment: manager.paymentMethod.rawValue,
                    onCall: { manager.showNotice("Đang gọi khách (demo).") },
                    onMessage: { manager.showNotice("Đã mở trò chuyện với khách (demo).") }
                )

                Button {
                    if arrived {
                        manager.startTrip()
                    } else {
                        manager.arriveAtPickup()
                    }
                } label: {
                    HStack(spacing: 7) {
                        Image(systemName: arrived ? "car.fill" : "checkmark")
                            .font(.system(size: 14, weight: .bold))
                        Text(arrived ? "Bắt đầu chuyến" : "Đã đến điểm đón")
                    }
                }
                .buttonStyle(ToiPrimaryButtonStyle())

                Text(
                    arrived
                        ? "Xác nhận khách đã lên xe trước khi bắt đầu chuyến."
                        : "Khi tới điểm hẹn, bấm “Đã đến điểm đón” để báo khách."
                )
                .font(.system(size: 9, weight: .medium))
                .foregroundStyle(Color.toiMuted)
            }
            .padding(.horizontal, 20)
            .padding(.top, 9)
            .padding(.bottom, 22)
        }
        .background(
            ToiSheetShape(radius: 32)
                .fill(Color.white)
                .shadow(color: Color.toiInk.opacity(0.13), radius: 28, y: -8)
        )
    }
}

// MARK: - Driver in trip

private struct DriverInTripView: View {
    @ObservedObject var manager: TripManager

    private var stage: TripStage { manager.currentTripStage }

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .top) {
                StylizedMapView(style: .route, progress: 0.74, showDriver: true)
                    .ignoresSafeArea(edges: .top)

                LinearGradient(
                    colors: [.white.opacity(0.9), .clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 150)
                .ignoresSafeArea(edges: .top)
                .allowsHitTesting(false)

                VStack(spacing: 0) {
                    HStack(spacing: 8) {
                        ToiStatusChip(
                            text: "Đang chở khách",
                            symbol: "car.fill",
                            tint: .toiCoral
                        )
                        Spacer(minLength: 4)
                        ToiStatusChip(
                            text: "12 phút",
                            symbol: "clock.fill",
                            tint: .toiInk
                        )
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 10)

                    Spacer(minLength: 8)

                    sheet
                        .frame(height: min(max(proxy.size.height * 0.55, 355), 500))
                }
            }
        }
    }

    private var sheet: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 13) {
                Capsule()
                    .fill(Color.toiLine)
                    .frame(width: 42, height: 4)
                    .frame(maxWidth: .infinity)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Đang chở khách")
                        .font(.system(size: 24, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("Đến \(manager.dropoff)")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                        .lineLimit(1)
                }

                TripProgressView(stage: stage)

                RouteStopsView(
                    pickup: manager.pickup,
                    dropoff: manager.dropoff,
                    compact: true
                )

                HStack(spacing: 7) {
                    MiniPill(text: manager.distanceLabel, icon: "arrow.left.and.right")
                    MiniPill(text: manager.paymentMethod.rawValue, icon: manager.paymentMethod.symbol)
                    Spacer(minLength: 0)
                    Text(manager.fareLabel)
                        .font(.system(size: 17, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                }

                RiderContactCard(
                    payment: manager.paymentMethod.rawValue,
                    onCall: { manager.showNotice("Đang gọi khách (demo).") },
                    onMessage: { manager.showNotice("Đã mở trò chuyện với khách (demo).") }
                )

                Button {
                    manager.completeTrip()
                } label: {
                    HStack(spacing: 7) {
                        Image(systemName: "flag.checkered")
                            .font(.system(size: 14, weight: .bold))
                        Text("Hoàn tất chuyến")
                    }
                }
                .buttonStyle(ToiPrimaryButtonStyle())

                Text("Hoàn tất chuyến để xem biên lai và cập nhật thu nhập trong ngày.")
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
            }
            .padding(.horizontal, 20)
            .padding(.top, 9)
            .padding(.bottom, 22)
        }
        .background(
            ToiSheetShape(radius: 32)
                .fill(Color.white)
                .shadow(color: Color.toiInk.opacity(0.13), radius: 28, y: -8)
        )
    }
}

// MARK: - Driver receipt

private struct DriverReceiptView: View {
    @ObservedObject var manager: TripManager
    let onNewOffer: () -> Void
    let onOverview: () -> Void
    let onIncome: () -> Void

    var body: some View {
        ScrollView(showsIndicators: false) {
            VStack(spacing: 15) {
                HStack {
                    ToiWordmark(size: 26)
                    Spacer()
                    ToiStatusChip(text: "Biên lai", symbol: "doc.text.fill", tint: .toiOnline)
                }

                VStack(spacing: 6) {
                    ZStack {
                        Circle()
                            .fill(Color.toiOnline.opacity(0.12))
                            .frame(width: 72, height: 72)
                        Circle()
                            .fill(Color.toiOnline)
                            .frame(width: 50, height: 50)
                        Image(systemName: "checkmark")
                            .font(.system(size: 22, weight: .black))
                            .foregroundStyle(.white)
                    }
                    Text("Chuyến hoàn tất")
                        .font(.system(size: 24, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("Thu nhập ước tính")
                        .font(.system(size: 10, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                    Text(manager.fareLabel)
                        .font(.system(size: 36, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                }

                HStack(spacing: 8) {
                    DriverStatTile(
                        value: toiVND(manager.incomeToday),
                        label: "Thu nhập hôm nay",
                        icon: "banknote.fill",
                        tint: .toiOnline
                    )
                    DriverStatTile(
                        value: "\(manager.tripsToday)",
                        label: "Chuyến hôm nay",
                        icon: "car.fill",
                        tint: .toiCoral
                    )
                }

                VStack(alignment: .leading, spacing: 9) {
                    HStack {
                        Text("Biên lai chuyến đi")
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                        Spacer()
                        Text("TỚI · \(manager.selectedService.title)")
                            .font(.system(size: 9, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiCoral)
                    }

                    Divider().overlay(Color.toiLine)

                    ReceiptRow(label: "Khách", value: "Khách TỚI")
                    ReceiptRow(label: "Thanh toán", value: manager.paymentMethod.rawValue)
                    ReceiptRow(label: "Khoảng cách", value: manager.distanceLabel)
                    ReceiptRow(label: "Biển số", value: DemoData.plate)

                    RouteStopsView(
                        pickup: manager.pickup,
                        dropoff: manager.dropoff,
                        compact: true
                    )
                    .padding(.top, 2)

                    Divider().overlay(Color.toiLine)

                    HStack {
                        Text("Tổng thu nhập")
                            .font(.system(size: 13, weight: .bold, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                        Spacer()
                        Text(manager.fareLabel)
                            .font(.system(size: 18, weight: .black, design: .rounded))
                            .foregroundStyle(Color.toiInk)
                    }
                }
                .toiCard(padding: 15)

                Button(action: onNewOffer) {
                    Text("Nhận chuyến mới")
                }
                .buttonStyle(ToiPrimaryButtonStyle())

                HStack(spacing: 10) {
                    Button(action: onOverview) {
                        Text("Về tổng quan")
                    }
                    .buttonStyle(ToiSecondaryButtonStyle())

                    Button(action: onIncome) {
                        Text("Xem thu nhập")
                    }
                    .buttonStyle(ToiSecondaryButtonStyle())
                }

                Text("Thu nhập, chuyến và biên lai là dữ liệu mô phỏng cục bộ.")
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
            .padding(.bottom, 24)
        }
        .background(Color.toiCream.ignoresSafeArea())
    }
}

private struct DriverStatTile: View {
    var value: String
    var label: String
    var icon: String
    var tint: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Image(systemName: icon)
                .font(.system(size: 15, weight: .bold))
                .foregroundStyle(tint)
            Text(value)
                .font(.system(size: 15, weight: .black, design: .rounded))
                .foregroundStyle(Color.toiInk)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Text(label)
                .font(.system(size: 9, weight: .medium))
                .foregroundStyle(Color.toiMuted)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(13)
        .background(Color.white, in: RoundedRectangle(cornerRadius: 17, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 17, style: .continuous)
                .stroke(Color.toiLine, lineWidth: 1)
        )
    }
}

// MARK: - Driver trips

private struct DriverTripsView: View {
    @ObservedObject var manager: TripManager
    let onFind: () -> Void

    private var totalToday: Int {
        manager.driverTrips.reduce(0) { $0 + $1.fare }
    }

    var body: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    ToiWordmark(size: 27)
                    Spacer()
                    ToiStatusChip(text: "Hôm nay", symbol: "calendar", tint: .toiCoral)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text("Chuyến của tôi")
                        .font(.system(size: 28, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("\(manager.driverTrips.count) chuyến · \(toiVND(totalToday))")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }

                ForEach(manager.driverTrips) { ride in
                    Button {
                        manager.showNotice("Đã mở chuyến \(ride.whenLabel): \(ride.pickup) → \(ride.dropoff).")
                    } label: {
                        DriverTripRow(ride: ride)
                    }
                    .buttonStyle(.plain)
                }

                Button(action: onFind) {
                    Text("Tìm chuyến mới")
                }
                .buttonStyle(ToiPrimaryButtonStyle())
                .padding(.top, 2)
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
            .padding(.bottom, 24)
        }
        .background(Color.toiCream.ignoresSafeArea())
    }
}

private struct DriverTripRow: View {
    var ride: CompletedRide

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(ride.whenLabel)
                    .font(.system(size: 10, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiCoral)
                Spacer()
                Text("HOÀN TẤT")
                    .font(.system(size: 8, weight: .bold, design: .rounded))
                    .tracking(0.7)
                    .foregroundStyle(Color.toiOnline)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(Color.toiOnline.opacity(0.1), in: Capsule())
            }

            RouteStopsView(
                pickup: ride.pickup,
                dropoff: ride.dropoff,
                compact: true
            )

            Divider().overlay(Color.toiLine)

            HStack {
                Text(ride.service)
                    .font(.system(size: 10, weight: .semibold, design: .rounded))
                    .foregroundStyle(Color.toiMuted)
                Spacer()
                Text(toiVND(ride.fare))
                    .font(.system(size: 14, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiInk)
            }
        }
        .toiCard(padding: 14)
    }
}

// MARK: - Driver income

private struct DriverIncomeView: View {
    @ObservedObject var manager: TripManager
    let onTrips: () -> Void

    private let dailyValues = [640_000, 820_000, 580_000, 960_000, 1_250_000, 740_000, 1_100_000]
    private let dayLabels = ["T2", "T3", "T4", "T5", "T6", "T7", "CN"]

    var body: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    ToiWordmark(size: 27)
                    Spacer()
                    ToiStatusChip(text: "4.9 ★", symbol: "star.fill", tint: .toiAmber)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text("Thu nhập")
                        .font(.system(size: 28, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text("Hiệu suất chạy xe của bạn trong tuần.")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(Color.toiMuted)
                }

                VStack(alignment: .leading, spacing: 13) {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("THU NHẬP HÔM NAY")
                                .font(.system(size: 9, weight: .bold, design: .rounded))
                                .tracking(1)
                                .foregroundStyle(.white.opacity(0.65))
                            Text(toiVND(manager.incomeToday))
                                .font(.system(size: 29, weight: .black, design: .rounded))
                                .foregroundStyle(.white)
                        }
                        Spacer()
                        ZStack {
                            Circle()
                                .fill(.white.opacity(0.14))
                                .frame(width: 44, height: 44)
                            Image(systemName: "arrow.up.right")
                                .font(.system(size: 17, weight: .bold))
                                .foregroundStyle(Color.toiCoralBright)
                        }
                    }

                    Text("+12% so với hôm qua · \(manager.tripsToday) chuyến")
                        .font(.system(size: 10, weight: .semibold, design: .rounded))
                        .foregroundStyle(.white.opacity(0.7))

                    HStack(alignment: .bottom, spacing: 9) {
                        ForEach(dailyValues.indices, id: \.self) { index in
                            let value = dailyValues[index]
                            VStack(spacing: 5) {
                                Spacer(minLength: 0)
                                RoundedRectangle(cornerRadius: 5, style: .continuous)
                                    .fill(index == 4 ? Color.toiCoralBright : Color.white.opacity(0.22))
                                    .frame(height: max(10, CGFloat(value) / 1_250_000 * 82))
                                Text(dayLabels[index])
                                    .font(.system(size: 8, weight: .bold, design: .rounded))
                                    .foregroundStyle(index == 4 ? Color.white : Color.white.opacity(0.5))
                            }
                            .frame(maxWidth: .infinity)
                            .frame(height: 108)
                        }
                    }
                }
                .padding(17)
                .background(
                    LinearGradient(
                        colors: [.toiInk, .toiInkSoft],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ),
                    in: RoundedRectangle(cornerRadius: 24, style: .continuous)
                )

                ToiSectionLabel(text: "Phương thức nhận tiền")

                IncomeBreakdownRow(
                    icon: "banknote.fill",
                    title: "Tiền mặt",
                    amount: 820_000,
                    tint: .toiOnline
                )
                IncomeBreakdownRow(
                    icon: "creditcard.fill",
                    title: "Ví điện tử",
                    amount: 430_000,
                    tint: .toiCoral
                )

                Button(action: onTrips) {
                    Text("Xem chuyến hôm nay")
                }
                .buttonStyle(ToiPrimaryButtonStyle())

                Button {
                    manager.showNotice("Yêu cầu rút tiền đã được ghi nhận (demo).")
                } label: {
                    Text("Rút tiền (demo)")
                }
                .buttonStyle(ToiSecondaryButtonStyle())

                Text("Số liệu thu nhập là mô phỏng, không kết nối ngân hàng thật.")
                    .font(.system(size: 9, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
            .padding(.bottom, 24)
        }
        .background(Color.toiCream.ignoresSafeArea())
    }
}

private struct IncomeBreakdownRow: View {
    var icon: String
    var title: String
    var amount: Int
    var tint: Color

    var body: some View {
        HStack(spacing: 11) {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(tint.opacity(0.12))
                    .frame(width: 38, height: 38)
                Image(systemName: icon)
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(tint)
            }
            Text(title)
                .font(.system(size: 12, weight: .bold, design: .rounded))
                .foregroundStyle(Color.toiInk)
            Spacer()
            Text(toiVND(amount))
                .font(.system(size: 12, weight: .black, design: .rounded))
                .foregroundStyle(Color.toiInk)
        }
        .padding(12)
        .background(Color.white, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Color.toiLine, lineWidth: 1)
        )
    }
}

// MARK: - Rider contact card

private struct RiderContactCard: View {
    var payment: String
    var onCall: () -> Void
    var onMessage: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            ZStack {
                Circle()
                    .fill(Color.toiInk)
                    .frame(width: 38, height: 38)
                Text("K")
                    .font(.system(size: 13, weight: .black, design: .rounded))
                    .foregroundStyle(.white)
            }

            VStack(alignment: .leading, spacing: 2) {
                Text("Khách TỚI")
                    .font(.system(size: 12, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk)
                Text("Thanh toán · \(payment)")
                    .font(.system(size: 10, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
            }

            Spacer(minLength: 4)

            Button(action: onCall) {
                Image(systemName: "phone.fill")
                    .font(.system(size: 13, weight: .bold))
                    .foregroundStyle(Color.toiCoral)
                    .frame(width: 34, height: 34)
                    .background(Color.toiPeach, in: Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Gọi khách")

            Button(action: onMessage) {
                Image(systemName: "message.fill")
                    .font(.system(size: 13, weight: .bold))
                    .foregroundStyle(Color.toiCoral)
                    .frame(width: 34, height: 34)
                    .background(Color.toiPeach, in: Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Nhắn khách")
        }
        .padding(11)
        .background(Color.white, in: RoundedRectangle(cornerRadius: 17, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 17, style: .continuous)
                .stroke(Color.toiLine, lineWidth: 1)
        )
    }
}

// MARK: - Profile sheet

private struct ProfileSheet: View {
    var role: DemoRole
    var onSwitchRole: () -> Void
    var onClose: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                ToiLogoMark(size: 46)
                VStack(alignment: .leading, spacing: 2) {
                    Text("An Nguyễn")
                        .font(.system(size: 18, weight: .black, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Text(role == .rider ? "Khách hàng TỚI" : "Tài xế TỚI")
                        .font(.system(size: 11, weight: .semibold, design: .rounded))
                        .foregroundStyle(Color.toiCoral)
                }
                Spacer()
                ToiIconButton(
                    symbol: "xmark",
                    accessibilityLabel: "Đóng",
                    action: onClose
                )
            }

            VStack(spacing: 10) {
                ProfileRow(icon: "mappin.and.ellipse", title: "Vị trí", value: "Hà Nội, Việt Nam")
                ProfileRow(icon: "phone.fill", title: "Số điện thoại", value: "09xx 123 456")
                ProfileRow(icon: "dot.radiowaves.left.and.right", title: "Màn hình khoá", value: "Đang bật")
                ProfileRow(icon: "checkmark.seal.fill", title: "Phiên bản", value: "Demo 1.0 · iOS 17")
            }

            Button(action: onSwitchRole) {
                Text(role == .rider ? "Chuyển sang chế độ tài xế" : "Chuyển sang chế độ khách")
            }
            .buttonStyle(ToiPrimaryButtonStyle())

            Button(action: onClose) {
                Text("Đóng")
            }
            .buttonStyle(ToiSecondaryButtonStyle())

            Text("TỚI · Tới nơi, đúng hẹn. Bản demo cục bộ, không gửi dữ liệu ra ngoài.")
                .font(.system(size: 9, weight: .medium))
                .foregroundStyle(Color.toiMuted)
                .frame(maxWidth: .infinity)
                .multilineTextAlignment(.center)
        }
        .padding(20)
        .background(Color.toiCream.ignoresSafeArea())
    }
}

private struct ProfileRow: View {
    var icon: String
    var title: String
    var value: String

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: icon)
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(Color.toiCoral)
                .frame(width: 28)
            Text(title)
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(Color.toiMuted)
            Spacer()
            Text(value)
                .font(.system(size: 11, weight: .bold, design: .rounded))
                .foregroundStyle(Color.toiInk)
        }
        .padding(.vertical, 7)
    }
}

// MARK: - Driver card

private struct DriverCard: View {
    var onCall: () -> Void
    var onMessage: () -> Void

    var body: some View {
        HStack(spacing: 11) {
            ZStack {
                Circle()
                    .fill(Color.toiPeach)
                    .frame(width: 50, height: 50)
                Text(DemoData.driverInitials)
                    .font(.system(size: 14, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiCoral)
            }

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    Text(DemoData.driverName)
                        .font(.system(size: 14, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                    Image(systemName: "star.fill")
                        .font(.system(size: 9, weight: .bold))
                        .foregroundStyle(Color.toiAmber)
                    Text(DemoData.driverRating)
                        .font(.system(size: 10, weight: .bold, design: .rounded))
                        .foregroundStyle(Color.toiInk)
                }
                Text(DemoData.car)
                    .font(.system(size: 10, weight: .medium))
                    .foregroundStyle(Color.toiMuted)
                Text(DemoData.plate)
                    .font(.system(size: 10, weight: .black, design: .monospaced))
                    .foregroundStyle(Color.toiInk)
            }

            Spacer(minLength: 4)

            Button(action: onCall) {
                Image(systemName: "phone.fill")
                    .font(.system(size: 13, weight: .bold))
                    .foregroundStyle(Color.toiCoral)
                    .frame(width: 36, height: 36)
                    .background(Color.toiPeach, in: Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Gọi tài xế")

            Button(action: onMessage) {
                Image(systemName: "message.fill")
                    .font(.system(size: 13, weight: .bold))
                    .foregroundStyle(Color.toiCoral)
                    .frame(width: 36, height: 36)
                    .background(Color.toiPeach, in: Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Nhắn tài xế")
        }
        .padding(12)
        .background(Color.white, in: RoundedRectangle(cornerRadius: 19, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 19, style: .continuous)
                .stroke(Color.toiLine, lineWidth: 1)
        )
    }
}

// MARK: - Small pills

private struct MiniPill: View {
    var text: String
    var icon: String

    var body: some View {
        HStack(spacing: 4) {
            Image(systemName: icon)
                .font(.system(size: 9, weight: .bold))
            Text(text)
                .font(.system(size: 9, weight: .semibold, design: .rounded))
                .lineLimit(1)
        }
        .foregroundStyle(Color.toiInk)
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(Color.toiCream, in: Capsule())
    }
}

// MARK: - Motion accents

private struct PulsingDots: View {
    @State private var animate = false

    var body: some View {
        HStack(spacing: 3) {
            ForEach(0..<3, id: \.self) { index in
                Circle()
                    .fill(Color.toiCoral)
                    .frame(width: 5, height: 5)
                    .opacity(animate ? 1 : 0.2)
                    .animation(
                        .easeInOut(duration: 0.55)
                            .repeatForever(autoreverses: true)
                            .delay(Double(index) * 0.14),
                        value: animate
                    )
            }
        }
        .onAppear { animate = true }
        .accessibilityHidden(true)
    }
}

private struct PulsingRings: View {
    var active: Bool
    var symbol: String

    @State private var animate = false

    var body: some View {
        ZStack {
            ForEach(0..<3, id: \.self) { index in
                Circle()
                    .stroke(Color.toiCoral.opacity(0.32), lineWidth: 2)
                    .frame(width: 82, height: 82)
                    .scaleEffect(animate && active ? 1.8 : 0.8)
                    .opacity(animate && active ? 0 : 0.7)
                    .animation(
                        .easeOut(duration: 2.1)
                            .repeatForever(autoreverses: false)
                            .delay(Double(index) * 0.55),
                        value: animate
                    )
            }

            Circle()
                .fill(Color.white)
                .frame(width: 58, height: 58)
                .shadow(color: Color.toiInk.opacity(0.18), radius: 16, y: 8)

            Circle()
                .fill(Color.toiCoral)
                .frame(width: 38, height: 38)

            Image(systemName: symbol)
                .font(.system(size: 15, weight: .black))
                .foregroundStyle(.white)
        }
        .onAppear { animate = active }
        .onChange(of: active) { _, newValue in animate = newValue }
        .accessibilityHidden(true)
    }
}

// MARK: - In-app Dynamic Island preview

private struct FallbackDynamicIsland: View {
    var stage: TripStage
    var eta: String
    var pickup: String
    var dropoff: String
    var driverName: String
    var plate: String
    var progress: Double
    var fare: String

    @State private var expanded = false

    var body: some View {
        VStack(spacing: 0) {
            Button {
                withAnimation(.spring(response: 0.42, dampingFraction: 0.8)) {
                    expanded.toggle()
                }
            } label: {
                HStack(spacing: 9) {
                    ZStack {
                        Circle()
                            .fill(Color.toiCoral)
                            .frame(width: 26, height: 26)
                        Image(systemName: "car.fill")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(.white)
                    }

                    VStack(alignment: .leading, spacing: 0) {
                        Text(stage.compactTitle)
                            .font(.system(size: 11, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                        Text(expanded ? "TỚI · Trực tiếp" : "Chạm để mở rộng")
                            .font(.system(size: 8, weight: .medium))
                            .foregroundStyle(.white.opacity(0.45))
                    }

                    Spacer(minLength: 6)

                    Text(eta)
                        .font(.system(size: 11, weight: .black, design: .rounded))
                        .foregroundStyle(.white)
                        .monospacedDigit()

                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                        .font(.system(size: 9, weight: .bold))
                        .foregroundStyle(.white.opacity(0.55))
                }
                .padding(.horizontal, 12)
                .frame(height: 42)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Bản xem trước Dynamic Island. Chạm để mở rộng.")

            if expanded {
                VStack(alignment: .leading, spacing: 9) {
                    Divider()
                        .overlay(Color.white.opacity(0.12))

                    HStack {
                        Text(stage.title)
                            .font(.system(size: 12, weight: .bold, design: .rounded))
                            .foregroundStyle(.white)
                        Spacer()
                        Text("TỚI · TRỰC TIẾP")
                            .font(.system(size: 8, weight: .black, design: .rounded))
                            .tracking(0.7)
                            .foregroundStyle(Color.toiCoralBright)
                    }

                    VStack(alignment: .leading, spacing: 7) {
                        islandRouteRow(
                            dot: Color.toiOnline,
                            label: "Đón",
                            value: pickup
                        )
                        islandRouteRow(
                            dot: Color.toiCoral,
                            label: "Đến",
                            value: dropoff
                        )
                    }

                    GeometryReader { proxy in
                        ZStack(alignment: .leading) {
                            Capsule()
                                .fill(Color.white.opacity(0.14))
                            Capsule()
                                .fill(Color.toiCoral)
                                .frame(width: max(6, proxy.size.width * CGFloat(min(max(progress, 0), 1))))
                        }
                    }
                    .frame(height: 4)

                    HStack(spacing: 7) {
                        ZStack {
                            Circle()
                                .fill(Color.toiPeach)
                                .frame(width: 22, height: 22)
                            Text(DemoData.driverInitials)
                                .font(.system(size: 7, weight: .black, design: .rounded))
                                .foregroundStyle(Color.toiCoral)
                        }
                        Text(driverName)
                            .font(.system(size: 9, weight: .semibold, design: .rounded))
                            .foregroundStyle(.white.opacity(0.82))
                            .lineLimit(1)

                        Text(plate)
                            .font(.system(size: 8, weight: .bold, design: .monospaced))
                            .foregroundStyle(.white.opacity(0.72))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(Color.white.opacity(0.1), in: Capsule())

                        Spacer(minLength: 4)

                        Text(fare)
                            .font(.system(size: 11, weight: .black, design: .rounded))
                            .foregroundStyle(.white)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.top, 2)
                .padding(.bottom, 13)
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .frame(maxWidth: expanded ? 348 : 254)
        .background(
            LinearGradient(
                colors: [Color.black, Color(toiHex: 0x171B27)],
                startPoint: .top,
                endPoint: .bottom
            ),
            in: RoundedRectangle(cornerRadius: expanded ? 28 : 22, style: .continuous)
        )
        .overlay(
            RoundedRectangle(cornerRadius: expanded ? 28 : 22, style: .continuous)
                .stroke(Color.white.opacity(0.08), lineWidth: 1)
        )
        .shadow(color: Color.black.opacity(0.28), radius: 20, y: 10)
        .animation(.spring(response: 0.42, dampingFraction: 0.82), value: expanded)
    }

    private func islandRouteRow(dot: Color, label: String, value: String) -> some View {
        HStack(alignment: .top, spacing: 7) {
            Circle()
                .fill(dot)
                .frame(width: 6, height: 6)
                .padding(.top, 3)
            Text(label)
                .font(.system(size: 8, weight: .bold, design: .rounded))
                .foregroundStyle(.white.opacity(0.48))
                .frame(width: 22, alignment: .leading)
            Text(value)
                .font(.system(size: 9, weight: .semibold, design: .rounded))
                .foregroundStyle(.white.opacity(0.86))
                .lineLimit(1)
            Spacer(minLength: 0)
        }
    }
}

// MARK: - Stylised map

private struct StylizedMapView: View {
    enum Style: Equatable {
        case home
        case route
    }

    var style: Style
    var progress: Double
    var showDriver: Bool = false

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false

    private let carPositions: [CGPoint] = [
        CGPoint(x: 0.18, y: 0.31),
        CGPoint(x: 0.56, y: 0.22),
        CGPoint(x: 0.72, y: 0.6),
        CGPoint(x: 0.43, y: 0.78)
    ]

    private let carRotations: [Double] = [-24, 18, 8, -12]

    private var clampedProgress: CGFloat {
        CGFloat(min(max(progress, 0.02), 1))
    }

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size

            ZStack {
                LinearGradient(
                    colors: [
                        Color(toiHex: 0xF2EDE5),
                        Color(toiHex: 0xFBF8F3)
                    ],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )

                Canvas { context, canvasSize in
                    for row in 0..<5 {
                        for column in 0..<4 {
                            let width = canvasSize.width * 0.13
                            let height = canvasSize.height * 0.072
                            let x = canvasSize.width * 0.055 + CGFloat(column) * canvasSize.width * 0.245
                            let y = canvasSize.height * 0.06 + CGFloat(row) * canvasSize.height * 0.19
                            let rect = CGRect(x: x, y: y, width: width, height: height)
                            let path = RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .path(in: rect)
                            context.fill(
                                path,
                                with: .color(Color.toiMapBlock.opacity(row.isMultiple(of: 2) ? 0.88 : 0.58))
                            )
                        }
                    }

                    var roads = Path()
                    for index in 0..<4 {
                        let x = canvasSize.width * (0.15 + CGFloat(index) * 0.24)
                        roads.move(to: CGPoint(x: x, y: -30))
                        roads.addLine(to: CGPoint(x: x - 18, y: canvasSize.height + 30))
                    }
                    for index in 0..<4 {
                        let y = canvasSize.height * (0.12 + CGFloat(index) * 0.22)
                        roads.move(to: CGPoint(x: -30, y: y))
                        roads.addLine(to: CGPoint(x: canvasSize.width + 30, y: y - 14))
                    }
                    context.stroke(
                        roads,
                        with: .color(Color.white.opacity(0.94)),
                        style: StrokeStyle(lineWidth: 14, lineCap: .round)
                    )
                    context.stroke(
                        roads,
                        with: .color(Color.toiLine.opacity(0.6)),
                        style: StrokeStyle(lineWidth: 1)
                    )

                    var avenue = Path()
                    avenue.move(to: CGPoint(x: -20, y: canvasSize.height * 0.8))
                    avenue.addCurve(
                        to: CGPoint(x: canvasSize.width + 20, y: canvasSize.height * 0.24),
                        control1: CGPoint(x: canvasSize.width * 0.35, y: canvasSize.height * 0.55),
                        control2: CGPoint(x: canvasSize.width * 0.62, y: canvasSize.height * 0.58)
                    )
                    context.stroke(
                        avenue,
                        with: .color(Color.white.opacity(0.96)),
                        style: StrokeStyle(lineWidth: 24, lineCap: .round)
                    )
                    context.stroke(
                        avenue,
                        with: .color(Color.toiAmber.opacity(0.32)),
                        style: StrokeStyle(lineWidth: 2, dash: [6, 8])
                    )
                }

                ZStack {
                    Ellipse()
                        .fill(Color.toiWater.opacity(0.75))
                    Text("HỒ HOÀN KIẾM")
                        .font(.system(size: 7, weight: .bold, design: .rounded))
                        .tracking(1)
                        .foregroundStyle(Color.toiInk.opacity(0.3))
                        .lineLimit(1)
                        .fixedSize()
                }
                .frame(width: size.width * 0.34, height: size.height * 0.145)
                .rotationEffect(.degrees(-7))
                .position(x: size.width * 0.53, y: size.height * 0.44)

                Text("TRÀNG TIỀN")
                    .font(.system(size: 6, weight: .bold, design: .rounded))
                    .tracking(0.9)
                    .foregroundStyle(Color.toiMuted.opacity(0.42))
                    .rotationEffect(.degrees(-7))
                    .position(x: size.width * 0.38, y: size.height * 0.22)

                Text("HÀNG BẠC")
                    .font(.system(size: 6, weight: .bold, design: .rounded))
                    .tracking(0.9)
                    .foregroundStyle(Color.toiMuted.opacity(0.42))
                    .rotationEffect(.degrees(-8))
                    .position(x: size.width * 0.36, y: size.height * 0.62)

                Text("BA ĐÌNH")
                    .font(.system(size: 6, weight: .bold, design: .rounded))
                    .tracking(1.1)
                    .foregroundStyle(Color.toiMuted.opacity(0.42))
                    .position(x: size.width * 0.82, y: size.height * 0.64)

                if style == .route {
                    ToiRouteLine()
                        .stroke(Color.white, style: StrokeStyle(lineWidth: 14, lineCap: .round))
                    ToiRouteLine()
                        .stroke(Color.toiLine.opacity(0.75), style: StrokeStyle(lineWidth: 10, lineCap: .round))
                    ToiRouteLine()
                        .trim(from: 0, to: clampedProgress)
                        .stroke(Color.toiCoral, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                        .shadow(color: Color.toiCoral.opacity(0.25), radius: 5)
                }

                pickupMarker
                    .position(x: size.width * 0.24, y: size.height * 0.7)

                dropoffMarker
                    .position(x: size.width * 0.78, y: size.height * 0.27)

                ForEach(0..<carPositions.count, id: \.self) { index in
                    let point = carPositions[index]
                    ZStack {
                        Circle()
                            .fill(Color.white.opacity(0.94))
                            .frame(width: 23, height: 23)
                            .shadow(color: Color.toiInk.opacity(0.12), radius: 4, y: 2)
                        Image(systemName: "car.fill")
                            .font(.system(size: 9, weight: .bold))
                            .foregroundStyle(Color.toiInk.opacity(0.55))
                    }
                    .rotationEffect(.degrees(carRotations[index]))
                    .opacity(style == .route ? 0.4 : 0.95)
                    .position(
                        x: size.width * point.x,
                        y: size.height * point.y
                    )
                }

                if showDriver {
                    ZStack {
                        Circle()
                            .fill(Color.white)
                            .frame(width: 34, height: 34)
                            .shadow(color: Color.toiInk.opacity(0.2), radius: 10, y: 5)
                        Circle()
                            .fill(Color.toiCoral)
                            .frame(width: 25, height: 25)
                        Image(systemName: "car.fill")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(.white)
                    }
                    .overlay(alignment: .topTrailing) {
                        Circle()
                            .fill(Color.toiOnline)
                            .frame(width: 7, height: 7)
                            .overlay(Circle().stroke(.white, lineWidth: 1.5))
                    }
                    .position(routePoint(clampedProgress, in: size))
                }
            }
        }
        .clipped()
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeOut(duration: 1.8).repeatForever(autoreverses: false)) {
                pulse = true
            }
        }
        .accessibilityHidden(true)
    }

    private var pickupMarker: some View {
        VStack(spacing: 3) {
            ZStack {
                Circle()
                    .stroke(Color.toiCoral.opacity(0.35), lineWidth: 2)
                    .frame(width: 34, height: 34)
                    .scaleEffect(pulse ? 1.6 : 0.75)
                    .opacity(pulse ? 0 : 0.7)
                Circle()
                    .fill(Color.white)
                    .frame(width: 27, height: 27)
                    .shadow(color: Color.toiInk.opacity(0.16), radius: 7, y: 3)
                Circle()
                    .fill(Color.toiCoral)
                    .frame(width: 12, height: 12)
            }
            Text("Hồ Hoàn Kiếm")
                .font(.system(size: 7, weight: .bold, design: .rounded))
                .foregroundStyle(Color.toiInk.opacity(0.75))
                .lineLimit(1)
                .padding(.horizontal, 5)
                .padding(.vertical, 2)
                .background(.white.opacity(0.9), in: Capsule())
        }
    }

    private var dropoffMarker: some View {
        VStack(spacing: 3) {
            ZStack {
                Circle()
                    .fill(Color.white)
                    .frame(width: 27, height: 27)
                    .shadow(color: Color.toiInk.opacity(0.16), radius: 7, y: 3)
                Image(systemName: "flag.checkered")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(Color.toiInk)
            }
            Text("Lotte Center")
                .font(.system(size: 7, weight: .bold, design: .rounded))
                .foregroundStyle(Color.toiInk.opacity(0.75))
                .lineLimit(1)
                .padding(.horizontal, 5)
                .padding(.vertical, 2)
                .background(.white.opacity(0.9), in: Capsule())
        }
    }

    private func routePoint(_ raw: CGFloat, in size: CGSize) -> CGPoint {
        let t = min(max(raw, 0), 1)
        let mt = 1 - t
        let start = CGPoint(x: size.width * 0.24, y: size.height * 0.7)
        let control1 = CGPoint(x: size.width * 0.38, y: size.height * 0.52)
        let control2 = CGPoint(x: size.width * 0.62, y: size.height * 0.55)
        let end = CGPoint(x: size.width * 0.78, y: size.height * 0.27)

        let x = mt * mt * mt * start.x
            + 3 * mt * mt * t * control1.x
            + 3 * mt * t * t * control2.x
            + t * t * t * end.x
        let y = mt * mt * mt * start.y
            + 3 * mt * mt * t * control1.y
            + 3 * mt * t * t * control2.y
            + t * t * t * end.y
        return CGPoint(x: x, y: y)
    }
}

private struct ToiRouteLine: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.width * 0.24, y: rect.height * 0.7))
        path.addCurve(
            to: CGPoint(x: rect.width * 0.78, y: rect.height * 0.27),
            control1: CGPoint(x: rect.width * 0.38, y: rect.height * 0.52),
            control2: CGPoint(x: rect.width * 0.62, y: rect.height * 0.55)
        )
        return path
    }
}

// MARK: - Bottom navigation

private struct ToiTabBar: View {
    var role: DemoRole
    var riderTab: RiderTab
    var driverTab: DriverTab
    var onRiderTab: (RiderTab) -> Void
    var onDriverTab: (DriverTab) -> Void
    var onCenter: () -> Void
    var onSwitchRole: () -> Void

    var body: some View {
        HStack(alignment: .center, spacing: 0) {
            if role == .rider {
                tabButton(
                    icon: "house.fill",
                    title: "Trang chủ",
                    selected: riderTab == .home
                ) {
                    onRiderTab(.home)
                }

                tabButton(
                    icon: "clock.arrow.circlepath",
                    title: "Chuyến đi",
                    selected: riderTab == .trips
                ) {
                    onRiderTab(.trips)
                }

                centerButton(label: "Đặt xe", icon: "car.fill")

                tabButton(
                    icon: "tag.fill",
                    title: "Ưu đãi",
                    selected: riderTab == .offers
                ) {
                    onRiderTab(.offers)
                }

                roleButton(label: "Tài xế")
            } else {
                tabButton(
                    icon: "house.fill",
                    title: "Tổng quan",
                    selected: driverTab == .overview
                ) {
                    onDriverTab(.overview)
                }

                tabButton(
                    icon: "list.bullet.rectangle.fill",
                    title: "Chuyến",
                    selected: driverTab == .trips
                ) {
                    onDriverTab(.trips)
                }

                centerButton(label: "Tìm khách", icon: "magnifyingglass")

                tabButton(
                    icon: "banknote.fill",
                    title: "Thu nhập",
                    selected: driverTab == .income
                ) {
                    onDriverTab(.income)
                }

                roleButton(label: "Khách")
            }
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 7)
        .background(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .fill(Color.white)
                .shadow(color: Color.toiInk.opacity(0.15), radius: 20, y: 8)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .stroke(Color.toiLine.opacity(0.6), lineWidth: 1)
        )
    }

    private func tabButton(
        icon: String,
        title: String,
        selected: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            VStack(spacing: 3) {
                ZStack {
                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                        .fill(selected ? Color.toiPeach : Color.clear)
                        .frame(width: 38, height: 26)
                    Image(systemName: icon)
                        .font(.system(size: 13, weight: selected ? .bold : .semibold))
                        .foregroundStyle(selected ? Color.toiCoral : Color.toiMuted)
                }
                Text(title)
                    .font(.system(size: 8, weight: selected ? .bold : .medium, design: .rounded))
                    .foregroundStyle(selected ? Color.toiCoral : Color.toiMuted)
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : AccessibilityTraits())
    }

    private func roleButton(label: String) -> some View {
        Button(action: onSwitchRole) {
            VStack(spacing: 3) {
                Image(systemName: "arrow.left.arrow.right")
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(Color.toiInk.opacity(0.55))
                    .frame(width: 38, height: 26)
                Text(label)
                    .font(.system(size: 8, weight: .bold, design: .rounded))
                    .foregroundStyle(Color.toiInk.opacity(0.65))
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(role == .rider ? "Chuyển sang chế độ tài xế" : "Chuyển sang chế độ khách")
    }

    private func centerButton(label: String, icon: String) -> some View {
        Button(action: onCenter) {
            VStack(spacing: 3) {
                ZStack {
                    Circle()
                        .fill(
                            LinearGradient(
                                colors: [.toiCoral, .toiCoralBright],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            )
                        )
                        .frame(width: 52, height: 52)
                        .shadow(color: Color.toiCoral.opacity(0.38), radius: 12, y: 7)
                    Image(systemName: icon)
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(.white)
                }
                Text(label)
                    .font(.system(size: 8, weight: .black, design: .rounded))
                    .foregroundStyle(Color.toiCoral)
                    .lineLimit(1)
            }
            .frame(width: 70)
            .offset(y: -13)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}



