import SwiftUI

/// The Mac app's dark palette.
extension Color {
    static let diveVoid = Color(dive: 0x000000)
    static let diveSidebar = Color(dive: 0x050506)
    static let diveSurface = Color(dive: 0x09090B)
    static let diveElevated = Color(dive: 0x111113)
    static let diveBorder = Color(dive: 0x303034)
    static let diveMuted = Color(dive: 0xB8B8C0)
    static let diveDim = Color(dive: 0x94949D)
    static let diveOnAccent = Color(dive: 0x0A0A0A)
    static let diveBlue = Color(dive: 0x0A84FF)
    static let diveSuccess = Color(dive: 0x81D7BC)
    static let diveWarning = Color(dive: 0xF3AB9E)

    private init(dive hex: Int) {
        self.init(.sRGB, red: Double(hex >> 16 & 0xFF) / 255, green: Double(hex >> 8 & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
}

extension View {
    /// The Mac app's black behind a list, form or scroll view.
    func diveScreen() -> some View {
        scrollContentBackground(.hidden).background(Color.diveVoid)
    }
}
