import XCTest
@testable import MyAudiobooks

final class ReleaseDatePresentationTests: XCTestCase {
    private let locale = Locale(identifier: "en_US_POSIX")
    func testISODateAndTimestampHaveSameReadableDayWithoutRawTime() {
        let date = ReleaseDatePresentation.text("2012-01-01", locale: locale)
        XCTAssertEqual(date, "Jan 1, 2012")
        XCTAssertEqual(ReleaseDatePresentation.text("2012-01-01T00:00:00Z", locale: locale), date)
        XCTAssertEqual(ReleaseDatePresentation.text("2012-01-01T00:00:00.123Z", locale: locale), date)
        XCTAssertEqual(ReleaseDatePresentation.text("2012-01-01T00:30:00+14:00", locale: locale), date, "The source's written release day must not shift with the device time zone")
    }
    func testYearOnlyRetainsPrecisionWithoutInventingMonthOrDay() {
        XCTAssertEqual(ReleaseDatePresentation.text(" 2012 ", locale: locale), "2012")
        XCTAssertNil(ReleaseDatePresentation.text("0000", locale: locale))
    }
    func testUnknownAndInvalidCalendarValuesRemainUnknown() {
        for value in [nil, "", "unknown", "2012-01", "2012-02-30", "2011-02-29", "2012-01-01garbage", "2012-01-01T99:99:99Z"] as [String?] {
            XCTAssertNil(ReleaseDatePresentation.text(value, locale: locale), value ?? "nil")
        }
        XCTAssertNotNil(ReleaseDatePresentation.text("2012-02-29", locale: locale))
    }
}
