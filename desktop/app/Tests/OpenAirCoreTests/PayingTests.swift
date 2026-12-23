import OpenAirCore
import Testing

@Suite struct PayingTests {
    @Test func payingIsNoticedAndOtherWordsAreNot() {
        for s in ["press #4 (button \"Pay now\")", "Click “Place order”", "press #1 (button \"Buy\")", "Send ₹500", "Checkout"] {
            #expect(Paying.pays(s), "\(s)")
        }
        for s in ["press #4 (button \"Send\")", "Delete “Report 12”", "Open the display settings", "press #2 (button \"Payload\")"] {
            #expect(!Paying.pays(s), "\(s)")
        }
    }
}
