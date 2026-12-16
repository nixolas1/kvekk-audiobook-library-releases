import SwiftUI

struct ListeningBars: View {
    let report: ListeningInsights
    @Environment(\.listenerPalette) private var palette
    @State private var selected: ListeningDay?
    private var unit: String {
        switch report.period {
        case .week: "Listening per day"
        case .month: "Listening per week"
        default: "Listening per month"
        }
    }

    var body: some View {
        let peak = report.buckets.map(\.seconds).max() ?? 0
        let unitSeconds: Double = peak < 60 ? 1 : peak < 3_600 ? 60 : 3_600
        let scale = max(1, ceil(peak / unitSeconds) * unitSeconds)
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(unit).font(.subheadline.weight(.medium))
                Spacer(minLength: 4)
                Text(PlaybackHistoryPresentation.exactDuration(scale)).font(.caption).foregroundStyle(palette.onSurfaceVariant)
            }
            HStack(alignment: .bottom, spacing: 0) {
                ForEach(Array(report.buckets.enumerated()), id: \.element.id) { index, bucket in
                    let active = selected == bucket.id
                    Button { selected = active ? nil : bucket.id } label: {
                        VStack(spacing: 4) {
                            ZStack(alignment: .bottom) {
                                Rectangle().fill(palette.outlineVariant).frame(height: 1)
                                if bucket.seconds > 0 {
                                    RoundedRectangle(cornerRadius: 3)
                                        .fill(palette.primary.opacity(selected == nil || active ? 1 : 0.5))
                                        .frame(maxWidth: 24)
                                        .frame(height: max(2, 64 * CGFloat(bucket.seconds / scale)))
                                }
                            }
                            .frame(height: 64, alignment: .bottom)
                            .padding(.horizontal, 3)
                            Text(axisLabel(bucket, index: index)).font(.caption2).foregroundStyle(palette.onSurfaceVariant)
                                .lineLimit(1).minimumScaleFactor(0.75)
                        }
                        .frame(maxWidth: .infinity)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(range(bucket))
                    .accessibilityValue(PlaybackHistoryPresentation.exactDuration(bucket.seconds))
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
            }
            if let bucket = report.buckets.first(where: { $0.id == selected }) {
                Text("\(range(bucket)) · \(PlaybackHistoryPresentation.exactDuration(bucket.seconds))")
                    .font(.footnote).monospacedDigit()
            }
        }
        .onChange(of: report.period) { _, _ in selected = nil }
    }

    private func axisLabel(_ bucket: ListeningBucket, index: Int) -> String {
        var style = Date.FormatStyle(calendar: ListeningDay.calendar, timeZone: .gmt)
        switch report.period {
        case .week: style = style.weekday(.abbreviated)
        case .month: style = style.day()
        default:
            if report.buckets.count > 7 && !index.isMultiple(of: 2) { return " " }
            style = style.month(.abbreviated)
        }
        return bucket.start.date.formatted(style)
    }

    private func range(_ bucket: ListeningBucket) -> String {
        if bucket.start == bucket.end { return bucket.start.label }
        return "\(bucket.start.label) – \(bucket.end.label)"
    }
}

struct ListeningHeatmaps: View {
    let report: ListeningInsights
    @Environment(\.listenerPalette) private var palette
    @Environment(\.locale) private var locale
    @State private var year: Int?
    @State private var selectedDay: ListeningDay?
    @State private var selectedHour: ListeningHour?

    private var currentYear: Int {
        guard let year, report.years.contains(year) else { return report.today.year }
        return year
    }

    var body: some View {
        Section {
            calendar
        } header: { Text("Listening calendar") } footer: {
            if report.hasApproximateDates {
                Text("Older sessions have no saved time zone. Their dates and start hours use your current time zone and are approximate.")
            }
        }
        Section {
            hours
        } header: { Text("Time of day") } footer: {
            if !report.hours.isEmpty {
                Text(report.hasApproximateHours
                     ? "Older listening is grouped by approximate start hour. Pauses add no time."
                     : "Grouped by the local weekday and hour recorded during playback.")
            }
        }
        .onChange(of: report.period) { _, _ in selectedHour = nil }
        .onChange(of: currentYear) { _, _ in selectedDay = nil }
    }

    private var calendar: some View {
        let year = currentYear
        let dates = ListeningDay.weeks(in: year).flatMap { $0 }
        let cells: [Double?] = dates.map { date in
            guard let date, date <= report.today else { return nil }
            return report.days[date, default: 0]
        }
        let total = cells.compactMap { $0 }.reduce(0, +)
        let yearIndex = report.years.firstIndex(of: year) ?? 0
        let dayIndex = selectedDay.flatMap { dates.firstIndex(of: $0) }
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Text("January–December").font(.subheadline.weight(.medium))
                Spacer(minLength: 0)
                if yearIndex > 0 {
                    Button {
                        selectedDay = nil
                        self.year = report.years[yearIndex - 1]
                    } label: { Image(systemName: "chevron.backward").frame(width: 44, height: 44) }
                        .accessibilityLabel("Previous listening year")
                }
                Text(String(year)).font(.body.weight(.medium)).monospacedDigit()
                if yearIndex + 1 < report.years.count {
                    Button {
                        selectedDay = nil
                        self.year = report.years[yearIndex + 1]
                    } label: { Image(systemName: "chevron.forward").frame(width: 44, height: 44) }
                        .accessibilityLabel("Next listening year")
                }
            }.buttonStyle(.borderless)
            ListeningHeatGrid(cells: cells, labels: Self.monthLabels(for: locale), selected: dayIndex,
                              name: "Listening calendar for \(year)", value: calendarValue(total)) { index in
                selectedDay = dates[index]
            }
            .accessibilityIdentifier("listening-calendar")
            if let first = dates.compactMap({ $0 }).first, let last = dates.compactMap({ $0 }).last {
                let upper = min(last, report.today)
                let selection = Binding<Date>(get: { min(upper, max(first, selectedDay ?? upper)).date },
                                              set: { selectedDay = ListeningDay($0, offset: 0) })
                HStack(spacing: 8) {
                    if let selectedDay {
                        Text(PlaybackHistoryPresentation.exactDuration(report.days[selectedDay, default: 0]))
                            .font(.subheadline.weight(.medium)).monospacedDigit()
                    } else {
                        Text(total > 0 ? "\(PlaybackHistoryPresentation.exactDuration(total)) in \(String(year))" : "No listening recorded in \(String(year)).")
                            .font(.subheadline)
                    }
                    Spacer(minLength: 0)
                    DatePicker("Select listening day", selection: selection, in: first.date...upper.date, displayedComponents: .date)
                        .datePickerStyle(.compact).labelsHidden()
                        .environment(\.calendar, ListeningDay.calendar).environment(\.timeZone, .gmt)
                }
                if let selectedDay {
                    Button("Show \(String(year)) total") { self.selectedDay = nil }
                        .font(.subheadline).buttonStyle(.borderless)
                        .accessibilityValue("\(selectedDay.label) · \(PlaybackHistoryPresentation.exactDuration(report.days[selectedDay, default: 0]))")
                } else {
                    Text("Tap a day for its listening time.").font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
            }
        }
    }

    nonisolated static func monthLabels(for locale: Locale) -> [String] {
        // Keep the Gregorian UTC day arithmetic independent of the UI locale.
        var calendar = ListeningDay.calendar
        calendar.locale = locale
        let narrow = calendar.veryShortMonthSymbols
        return calendar.shortMonthSymbols.enumerated().map { index, name in
            name.count > 4 && narrow.indices.contains(index) ? narrow[index] : name
        }
    }

    private func calendarValue(_ total: Double) -> String {
        if let selectedDay { return "\(selectedDay.label), \(PlaybackHistoryPresentation.exactDuration(report.days[selectedDay, default: 0]))" }
        return "\(PlaybackHistoryPresentation.exactDuration(total)) recorded in \(currentYear)"
    }

    @ViewBuilder private var hours: some View {
        if report.hours.isEmpty {
            Text("No timed listening recorded in this period.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
        } else {
            let marks = (0..<168).map { ListeningHour(weekday: $0 % 7, hour: $0 / 7) }
            let cells = marks.map { report.hours[$0, default: 0] }
            let best = cells.indices.max(by: { cells[$0] < cells[$1] }) ?? 0
            let choice = selectedHour ?? marks[best]
            let amount = PlaybackHistoryPresentation.exactDuration(report.hours[choice, default: 0])
            VStack(alignment: .leading, spacing: 8) {
                Text(report.period.rawValue).font(.subheadline.weight(.medium))
                ListeningHeatGrid(cells: cells.map(Optional.some), labels: ["00", "03", "06", "09", "12", "15", "18", "21"],
                                  selected: marks.firstIndex(of: choice), name: "Listening by weekday and hour",
                                  value: "\(weekday(choice.weekday)), \(hourLabel(choice.hour)), \(amount)") { index in
                    selectedHour = marks[index]
                }.accessibilityIdentifier("listening-hours")
                HStack(spacing: 8) {
                    Menu(weekday(choice.weekday)) {
                        ForEach(0..<7, id: \.self) { day in
                            Button(weekday(day)) { selectedHour = .init(weekday: day, hour: choice.hour) }
                        }
                    }.accessibilityLabel("Weekday").accessibilityValue(weekday(choice.weekday))
                    Menu(hourLabel(choice.hour)) {
                        ForEach(0..<24, id: \.self) { hour in
                            Button(hourLabel(hour)) { selectedHour = .init(weekday: choice.weekday, hour: hour) }
                        }
                    }.accessibilityLabel("Hour").accessibilityValue(hourLabel(choice.hour))
                    Spacer(minLength: 0)
                    Text(amount).fontWeight(.medium).monospacedDigit()
                }
                .font(.subheadline).buttonStyle(.borderless).frame(minHeight: 44)
            }
        }
    }

    private func weekday(_ index: Int) -> String { Calendar.current.shortWeekdaySymbols[(index + 1) % 7] }
    private func hourLabel(_ hour: Int) -> String { String(format: "%02d:00–%02d:00", hour, hour + 1) }
}

/// Dense marks support direct selection, VoiceOver adjustment and the precise native
/// date/weekday/hour controls below. Nil cells are padding or future calendar dates.
private struct ListeningHeatGrid: View {
    let cells: [Double?]
    let labels: [String]
    let selected: Int?
    let name: String
    let value: String
    let select: (Int) -> Void
    @Environment(\.listenerPalette) private var palette
    private let rowHeight: CGFloat = 18

    var body: some View {
        let peak = cells.compactMap { $0 }.max() ?? 0
        let symbols = Calendar.current.shortWeekdaySymbols
        VStack(spacing: 4) {
            HStack(spacing: 0) {
                ForEach(labels.indices, id: \.self) { index in
                    Text(labels[index]).lineLimit(1).minimumScaleFactor(0.7)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }.padding(.leading, 34)
            HStack(spacing: 2) {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(0..<7, id: \.self) { row in
                        Text(symbols[(row + 1) % 7]).lineLimit(1).minimumScaleFactor(0.7).frame(height: rowHeight)
                    }
                }.frame(width: 32, alignment: .leading)
                GeometryReader { geometry in
                    let width = geometry.size.width / CGFloat(max(1, cells.count / 7))
                    Canvas { context, _ in
                        for index in cells.indices {
                            let rect = CGRect(x: CGFloat(index / 7) * width, y: CGFloat(index % 7) * rowHeight,
                                              width: max(1, width - 1), height: rowHeight - 2)
                            let path = Path(roundedRect: rect, cornerRadius: 1.5)
                            let color = cells[index].map { heat($0, peak: peak) } ?? palette.secondaryContainer.opacity(0.35)
                            context.fill(path, with: .color(color))
                            if index == selected { context.stroke(path, with: .color(palette.onSurface), lineWidth: 2) }
                        }
                    }
                    .contentShape(Rectangle())
                    .onTapGesture { location in
                        guard width > 0 else { return }
                        let index = Int(location.x / width) * 7 + min(6, Int(location.y / rowHeight))
                        if cells.indices.contains(index), cells[index] != nil { select(index) }
                    }
                }
            }
            .frame(height: rowHeight * 7)
            HStack(spacing: 4) {
                Spacer()
                Text("Less")
                ForEach(0..<5, id: \.self) { level in
                    RoundedRectangle(cornerRadius: 2).fill(heat(Double(level), peak: 4)).frame(width: 12, height: 12)
                }
                Text("More")
            }
        }
        .font(.caption2).foregroundStyle(palette.onSurfaceVariant)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(name).accessibilityValue(value)
        .accessibilityAdjustableAction { direction in
            let available = cells.indices.filter { cells[$0] != nil }
            guard let first = available.first, let last = available.last else { return }
            switch direction {
            case .increment: select(available.first { $0 > (selected ?? -1) } ?? last)
            case .decrement: select(available.last { $0 < (selected ?? cells.count) } ?? first)
            @unknown default: break
            }
        }
    }

    private func heat(_ seconds: Double, peak: Double) -> Color {
        guard seconds > 0, peak > 0 else { return palette.secondaryContainer }
        return palette.primary.opacity(0.2 + 0.2 * ceil(4 * seconds / peak))
    }
}
