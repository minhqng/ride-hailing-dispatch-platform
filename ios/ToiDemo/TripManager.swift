//
//  TripManager.swift
//  TỚI
//
//  Local-only demo state machine. It never performs network calls.
//

import ActivityKit
import Combine
import Foundation

// MARK: - Demo models

enum RidePhase: String, Equatable {
    case idle
    case finding
    case driverAssigned
    case arriving
    case inTrip
    case completed
}

struct ServiceOption: Identifiable, Hashable {
    let id: String
    let title: String
    let baseFare: Int
    let eta: String
    let blurb: String
    let symbol: String
}

struct DemoPlace: Identifiable, Hashable {
    let id: String
    let title: String
    let subtitle: String
    let distanceKm: Double

    var fullLabel: String {
        subtitle.isEmpty ? title : "\(title), \(subtitle)"
    }
}

struct CompletedRide: Identifiable, Hashable {
    let id: UUID
    let pickup: String
    let dropoff: String
    let driverName: String
    let service: String
    let fare: Int
    let whenLabel: String
    var rating: Int?

    init(
        id: UUID = UUID(),
        pickup: String,
        dropoff: String,
        driverName: String,
        service: String,
        fare: Int,
        whenLabel: String,
        rating: Int? = nil
    ) {
        self.id = id
        self.pickup = pickup
        self.dropoff = dropoff
        self.driverName = driverName
        self.service = service
        self.fare = fare
        self.whenLabel = whenLabel
        self.rating = rating
    }
}

enum PaymentMethod: String, CaseIterable, Identifiable {
    case cash = "Tiền mặt"
    case card = "Thẻ ngân hàng"
    case wallet = "Ví TỚI"

    var id: String { rawValue }

    var symbol: String {
        switch self {
        case .cash: return "banknote.fill"
        case .card: return "creditcard.fill"
        case .wallet: return "wallet.pass.fill"
        }
    }
}

enum DemoData {
    static let pickup = "Hồ Hoàn Kiếm, Quận Hoàn Kiếm"
    static let dropoff = "Lotte Center, Quận Ba Đình"
    static let driverName = "Nguyễn Minh"
    static let driverInitials = "NM"
    static let driverRating = "4.9"
    static let car = "Toyota Vios · Trắng"
    static let plate = "29A-123.45"
    static let distanceKm = 4.3
    static let baseFare = 55_000

    static let services: [ServiceOption] = [
        ServiceOption(
            id: "bike",
            title: "Xe máy",
            baseFare: 25_000,
            eta: "2 phút",
            blurb: "Nhanh, tiết kiệm",
            symbol: "bicycle"
        ),
        ServiceOption(
            id: "car",
            title: "Ô tô",
            baseFare: 55_000,
            eta: "4 phút",
            blurb: "Máy lạnh, thoải mái",
            symbol: "car.fill"
        ),
        ServiceOption(
            id: "xl",
            title: "Xe lớn",
            baseFare: 85_000,
            eta: "6 phút",
            blurb: "Nhóm đông, nhiều hành lý",
            symbol: "bus.fill"
        )
    ]

    static let savedPlaces: [DemoPlace] = [
        DemoPlace(id: "saved-home", title: "Nhà riêng", subtitle: "Tây Hồ", distanceKm: 6.8),
        DemoPlace(id: "saved-office", title: "Văn phòng", subtitle: "123 Phố Huế, Quận Hai Bà Trưng", distanceKm: 3.2)
    ]

    static let recentPlaces: [DemoPlace] = [
        DemoPlace(id: "recent-lotte", title: "Lotte Center", subtitle: "Quận Ba Đình", distanceKm: 4.3),
        DemoPlace(id: "recent-lake", title: "Hồ Hoàn Kiếm", subtitle: "Quận Hoàn Kiếm", distanceKm: 0.9),
        DemoPlace(id: "recent-airport", title: "Sân bay Nội Bài", subtitle: "Sóc Sơn", distanceKm: 24.5),
        DemoPlace(id: "recent-opera", title: "Nhà hát Lớn Hà Nội", subtitle: "Quận Hoàn Kiếm", distanceKm: 1.6),
        DemoPlace(id: "recent-oldquarter", title: "Phố cổ Hà Nội", subtitle: "Quận Hoàn Kiếm", distanceKm: 0.8)
    ]

    static let seedHistory: [CompletedRide] = [
        CompletedRide(
            pickup: "Hồ Hoàn Kiếm, Quận Hoàn Kiếm",
            dropoff: "Lotte Center, Quận Ba Đình",
            driverName: "Nguyễn Minh",
            service: "Ô tô",
            fare: 55_000,
            whenLabel: "Hôm nay · 09:12",
            rating: 5
        ),
        CompletedRide(
            pickup: "123 Phố Huế, Quận Hai Bà Trưng",
            dropoff: "Tây Hồ, Quận Tây Hồ",
            driverName: "Trần Hà",
            service: "Xe lớn",
            fare: 85_000,
            whenLabel: "Hôm qua · 18:40",
            rating: 5
        ),
        CompletedRide(
            pickup: "Lotte Center, Quận Ba Đình",
            dropoff: "Hồ Hoàn Kiếm, Quận Hoàn Kiếm",
            driverName: "Lê Phúc",
            service: "Xe máy",
            fare: 25_000,
            whenLabel: "22/11 · 07:35",
            rating: 4
        )
    ]

    static let seedDriverTrips: [CompletedRide] = [
        CompletedRide(
            pickup: "Hồ Hoàn Kiếm, Quận Hoàn Kiếm",
            dropoff: "Lotte Center, Quận Ba Đình",
            driverName: "Khách TỚI",
            service: "Ô tô",
            fare: 55_000,
            whenLabel: "09:12"
        ),
        CompletedRide(
            pickup: "Phố cổ Hà Nội, Quận Hoàn Kiếm",
            dropoff: "Vincom Bà Triệu, Quận Hai Bà Trưng",
            driverName: "Khách TỚI",
            service: "Ô tô",
            fare: 38_000,
            whenLabel: "08:34"
        ),
        CompletedRide(
            pickup: "Nhà hát Lớn Hà Nội, Quận Hoàn Kiếm",
            dropoff: "Sân bay Nội Bài, Sóc Sơn",
            driverName: "Khách TỚI",
            service: "Xe lớn",
            fare: 240_000,
            whenLabel: "06:55"
        )
    ]
}

// MARK: - State machine + Live Activity bridge

@MainActor
final class TripManager: ObservableObject {

    // Rider + shared trip state
    @Published private(set) var phase: RidePhase = .idle
    @Published private(set) var pickup = DemoData.pickup
    @Published private(set) var dropoff = DemoData.dropoff
    @Published private(set) var distanceKm = DemoData.distanceKm
    @Published private(set) var selectedServiceID = "car"
    @Published private(set) var paymentMethod: PaymentMethod = .cash
    @Published private(set) var promoApplied = false
    @Published var rating = 5
    @Published var tip = 0
    @Published var reviewText = ""

    // Driver demo state
    @Published var driverOnline = true
    @Published private(set) var isOfferPresented = false
    @Published private(set) var offerSecondsLeft = 15
    @Published private(set) var incomeToday = 1_250_000
    @Published private(set) var tripsToday = 12
    @Published private(set) var history: [CompletedRide] = DemoData.seedHistory
    @Published private(set) var driverTrips: [CompletedRide] = DemoData.seedDriverTrips

    // Feedback + Live Activity
    @Published var notice: String?
    @Published private(set) var liveActivityActive = false

    private var matchTask: Task<Void, Never>?
    private var arrivalTask: Task<Void, Never>?
    private var offerTask: Task<Void, Never>?
    private var noticeTask: Task<Void, Never>?
    private var activity: Activity<TripAttributes>?

    // MARK: Derived values

    var selectedService: ServiceOption {
        DemoData.services.first(where: { $0.id == selectedServiceID }) ?? DemoData.services[1]
    }

    var fareAmount: Int {
        guard promoApplied else { return selectedService.baseFare }
        return Int((Double(selectedService.baseFare) * 0.8).rounded())
    }

    var fareLabel: String { toiVND(fareAmount) }
    var distanceLabel: String { toiDistance(distanceKm) }

    var hasActiveRide: Bool {
        phase == .finding || phase == .driverAssigned || phase == .arriving || phase == .inTrip
    }

    var currentTripStage: TripStage {
        switch phase {
        case .idle: return .finding
        case .finding: return .finding
        case .driverAssigned: return .driverAssigned
        case .arriving: return .arriving
        case .inTrip: return .inTrip
        case .completed: return .completed
        }
    }

    var etaLabel: String {
        switch phase {
        case .idle: return "Sẵn sàng"
        case .finding: return "Đang tìm"
        case .driverAssigned: return "3 phút"
        case .arriving: return "Đang chờ"
        case .inTrip: return "12 phút"
        case .completed: return "Hoàn tất"
        }
    }

    var statusTitle: String {
        switch phase {
        case .idle: return "Sẵn sàng đặt xe"
        case .finding: return "Đang tìm tài xế"
        case .driverAssigned: return "Đã tìm thấy tài xế"
        case .arriving: return "Tài xế đang đến"
        case .inTrip: return "Đang di chuyển"
        case .completed: return "Chuyến đi hoàn tất"
        }
    }

    var allPlaces: [DemoPlace] {
        DemoData.savedPlaces + DemoData.recentPlaces
    }

    // MARK: Rider actions

    func bookRide() {
        guard phase == .idle || phase == .completed else {
            showNotice("Bạn đang có chuyến đang diễn ra.")
            return
        }

        matchTask?.cancel()
        arrivalTask?.cancel()
        offerTask?.cancel()

        isOfferPresented = false
        phase = .finding
        rating = 5
        tip = 0
        reviewText = ""
        pickup = DemoData.pickup

        startLiveActivity(stage: .finding)

        matchTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            guard !Task.isCancelled, let self, self.phase == .finding else { return }
            self.assignDriver()
        }
    }

    func assignDriver() {
        guard phase == .finding else { return }
        phase = .driverAssigned
        updateLiveActivity(stage: .driverAssigned)
        showNotice("Đã tìm thấy tài xế \(DemoData.driverName).")
        scheduleAutoArrival()
    }

    func arriveAtPickup() {
        guard phase == .driverAssigned || phase == .arriving else { return }
        arrivalTask?.cancel()
        guard phase != .arriving else {
            showNotice("Tài xế đang chờ bạn tại điểm hẹn.")
            return
        }
        phase = .arriving
        updateLiveActivity(stage: .arriving)
        showNotice("Tài xế đã đến điểm hẹn.")
    }

    func startTrip() {
        guard phase == .driverAssigned || phase == .arriving else { return }
        matchTask?.cancel()
        arrivalTask?.cancel()
        phase = .inTrip
        updateLiveActivity(stage: .inTrip)
        showNotice("Bắt đầu chuyến đi đến \(dropoff).")
    }

    func completeTrip() {
        guard phase == .inTrip else { return }
        matchTask?.cancel()
        arrivalTask?.cancel()
        phase = .completed
        endLiveActivity()

        let ride = CompletedRide(
            pickup: pickup,
            dropoff: dropoff,
            driverName: DemoData.driverName,
            service: selectedService.title,
            fare: fareAmount,
            whenLabel: "Vừa xong",
            rating: rating
        )
        history.insert(ride, at: 0)
        driverTrips.insert(ride, at: 0)
        incomeToday += fareAmount
        tripsToday += 1
        showNotice("Chuyến đi đã hoàn tất. Cảm ơn bạn đã đi cùng TỚI.")
    }

    func cancelRide(announce: Bool = true) {
        matchTask?.cancel()
        arrivalTask?.cancel()
        offerTask?.cancel()
        endLiveActivity(immediately: true)
        phase = .idle
        isOfferPresented = false
        if announce {
            showNotice("Đã huỷ chuyến.")
        }
    }

    func finishTrip() {
        endLiveActivity(immediately: true)
        phase = .idle
        rating = 5
        tip = 0
        reviewText = ""
    }

    func resetDemo() {
        cancelRide(announce: false)
        pickup = DemoData.pickup
        dropoff = DemoData.dropoff
        distanceKm = DemoData.distanceKm
        selectedServiceID = "car"
        paymentMethod = .cash
        promoApplied = false
        rating = 5
        tip = 0
        reviewText = ""
    }

    func selectService(id: String) {
        guard DemoData.services.contains(where: { $0.id == id }) else { return }
        selectedServiceID = id
    }

    func setPaymentMethod(_ method: PaymentMethod) {
        paymentMethod = method
        showNotice("Đã chọn thanh toán: \(method.rawValue).")
    }

    func chooseDestination(_ place: DemoPlace) {
        dropoff = place.fullLabel
        distanceKm = place.distanceKm
        showNotice("Điểm đến: \(place.fullLabel).")
    }

    func togglePromo() {
        promoApplied.toggle()
        showNotice(promoApplied ? "Đã áp dụng ưu đãi 20%." : "Đã bỏ áp dụng ưu đãi.")
    }

    func applyPromo() {
        guard !promoApplied else {
            showNotice("Ưu đãi 20% đã được áp dụng.")
            return
        }
        promoApplied = true
        showNotice("Đã áp dụng ưu đãi 20% cho chuyến này.")
    }

    func setTip(_ amount: Int) {
        tip = amount
    }

    func submitRating() {
        if !history.isEmpty {
            history[0].rating = rating
        }
        if !driverTrips.isEmpty {
            driverTrips[0].rating = rating
        }
        showNotice("Cảm ơn bạn đã đánh giá \(rating) sao.")
    }

    // MARK: Driver actions

    func toggleOnline() {
        driverOnline.toggle()
        showNotice(driverOnline ? "Bạn đang trực tuyến." : "Bạn đã chuyển sang ngoại tuyến.")
    }

    func startOffer() {
        guard !isOfferPresented else {
            showNotice("Chuyến mời đang chờ bạn phản hồi.")
            return
        }
        guard phase == .idle else {
            showNotice("Hãy hoàn tất chuyến hiện tại trước.")
            return
        }
        if !driverOnline {
            driverOnline = true
            showNotice("Đã bật trực tuyến để nhận chuyến.")
        }
        isOfferPresented = true
        offerSecondsLeft = 15
        offerTask?.cancel()
        offerTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard !Task.isCancelled, let self else { return }
                guard self.offerSecondsLeft > 0 else { return }
                self.offerSecondsLeft -= 1
            }
        }
    }

    func acceptOffer() {
        guard isOfferPresented else { return }
        offerTask?.cancel()
        isOfferPresented = false
        phase = .driverAssigned
        pickup = DemoData.pickup
        dropoff = DemoData.dropoff
        distanceKm = DemoData.distanceKm
        selectedServiceID = "car"
        startLiveActivity(stage: .driverAssigned)
        showNotice("Đã nhận chuyến. Đi đến điểm đón khách.")
    }

    func declineOffer() {
        offerTask?.cancel()
        isOfferPresented = false
        offerSecondsLeft = 15
        showNotice("Đã bỏ qua chuyến mẫu.")
    }

    // MARK: Feedback

    func showNotice(_ text: String) {
        notice = text
        noticeTask?.cancel()
        noticeTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_600_000_000)
            guard !Task.isCancelled else { return }
            self?.notice = nil
        }
    }

    // MARK: Live Activity

    /// Starts (or refreshes) the Live Activity for the current ride.
    func startLiveActivity(stage: TripStage) {
        guard #available(iOS 16.1, *) else {
            showNotice("Trạng thái trực tiếp cần iOS 16.1 trở lên.")
            return
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else {
            showNotice("Trạng thái trực tiếp đang tắt. Bật trong Cài đặt > TỚI.")
            return
        }

        if activity != nil {
            updateLiveActivity(stage: stage)
            return
        }

        let attributes = TripAttributes(
            tripID: UUID().uuidString,
            fare: fareLabel
        )
        let content = ActivityContent(
            state: contentState(for: stage),
            staleDate: Date().addingTimeInterval(60 * 20)
        )

        do {
            activity = try Activity<TripAttributes>.request(
                attributes: attributes,
                content: content,
                pushType: nil
            )
            liveActivityActive = true
        } catch {
            liveActivityActive = false
            showNotice("Không thể bật trạng thái trực tiếp. Kiểm tra cài đặt.")
        }
    }

    /// Pushes a new stage into the running Live Activity.
    func updateLiveActivity(stage: TripStage) {
        guard #available(iOS 16.1, *) else { return }
        guard let activity else { return }

        let content = ActivityContent(
            state: contentState(for: stage),
            staleDate: Date().addingTimeInterval(60 * 20)
        )
        Task {
            await activity.update(content)
        }
        liveActivityActive = true
    }

    /// Ends the Live Activity. Completion leaves the final state visible briefly.
    func endLiveActivity(immediately: Bool = false) {
        guard #available(iOS 16.1, *) else {
            liveActivityActive = false
            return
        }
        guard let activity else {
            liveActivityActive = false
            return
        }

        self.activity = nil
        liveActivityActive = false

        let content: ActivityContent<TripAttributes.ContentState>? = immediately
            ? nil
            : ActivityContent(
                state: contentState(for: .completed),
                staleDate: nil
            )
        let policy: ActivityUIDismissalPolicy = immediately
            ? .immediate
            : .after(Date().addingTimeInterval(6))

        Task {
            await activity.end(content, dismissalPolicy: policy)
        }
    }

    private func contentState(for stage: TripStage) -> TripAttributes.ContentState {
        let driverConnected = stage != .finding
        return TripAttributes.ContentState(
            stage: stage,
            eta: etaText(for: stage),
            pickup: pickup,
            dropoff: dropoff,
            driverName: driverConnected ? DemoData.driverName : "Đang kết nối",
            plate: driverConnected ? DemoData.plate : "—",
            progress: stage.progress
        )
    }

    private func etaText(for stage: TripStage) -> String {
        switch stage {
        case .finding: return "Đang tìm"
        case .driverAssigned: return "3 phút"
        case .arriving: return "Đang chờ"
        case .inTrip: return "12 phút"
        case .completed: return "Hoàn tất"
        }
    }

    // MARK: Timers

    private func scheduleAutoArrival() {
        arrivalTask?.cancel()
        arrivalTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 5_500_000_000)
            guard !Task.isCancelled, let self, self.phase == .driverAssigned else { return }
            self.arriveAtPickup()
        }
    }
}
