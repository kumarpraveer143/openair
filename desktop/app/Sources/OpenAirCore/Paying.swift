import Foundation

/// Whether a step the brain asks about spends money. These always ask, also in
/// the test version. The same words as clients/desktop/src/steps.rs.
public enum Paying {
    static let words = [
        "pay", "payment", "buy", "purchase", "order", "checkout", "subscribe", "donate", "transfer", "send money",
        "place bid", "withdraw", "deposit", "top up", "book now", "tip", "renew", "upgrade plan",
    ]

    public static func pays(_ summary: String) -> Bool {
        if summary.contains(where: { "$€£₹¥".contains($0) }) { return true }
        let parts = summary.lowercased().split(whereSeparator: { !$0.isLetter && !$0.isNumber })
        let line = " " + parts.joined(separator: " ") + " "
        return words.contains { line.contains(" \($0) ") }
    }

    #if PRODUCTION
    public static let asksBeforeRiskyByDefault = true
    #else
    public static let asksBeforeRiskyByDefault = false
    #endif
}
