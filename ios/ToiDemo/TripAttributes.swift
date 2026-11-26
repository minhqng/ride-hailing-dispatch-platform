//
//  TripAttributes.swift
//  TỚI
//
//  Shared between the app target and the Live Activity widget target.
//  This file deliberately has no dependency on the demo UI.
//

import ActivityKit
import Foundation

/// The five stages surfaced by the TỚI Live Activity.
enum TripStage: String, Codable, Hashable, CaseIterable, Sendable {
    case finding
    case driverAssigned
    case arriving
    case inTrip
    case completed

    /// Full Vietnamese status used in the app and on the Lock Screen.
    var title: String {
        switch self {
        case .finding: return "Đang tìm tài xế"
        case .driverAssigned: return "Đã tìm thấy tài xế"
        case .arriving: return "Tài xế đang đến"
        case .inTrip: return "Đang di chuyển"
        case .completed: return "Chuyến đi hoàn tất"
        }
    }

    /// Short status for the cramped Dynamic Island leading region.
    var compactTitle: String {
        switch self {
        case .finding: return "Đang tìm"
        case .driverAssigned: return "Đã nhận"
        case .arriving: return "Đang đến"
        case .inTrip: return "Đang đi"
        case .completed: return "Hoàn tất"
        }
    }

    var symbolName: String {
        switch self {
        case .finding: return "magnifyingglass"
        case .driverAssigned: return "checkmark.circle.fill"
        case .arriving: return "car.fill"
        case .inTrip: return "location.fill"
        case .completed: return "flag.checkered"
        }
    }

    /// 0...1 progress used by the route + widget progress bars.
    var progress: Double {
        switch self {
        case .finding: return 0.06
        case .driverAssigned: return 0.28
        case .arriving: return 0.48
        case .inTrip: return 0.74
        case .completed: return 1.0
        }
    }
}

struct TripAttributes: ActivityAttributes {
    /// Values that stay fixed for the life of the Live Activity.
    var tripID: String
    var fare: String

    struct ContentState: Codable, Hashable, Sendable {
        var stage: TripStage
        var eta: String
        var pickup: String
        var dropoff: String
        var driverName: String
        var plate: String
        var progress: Double
    }
}
