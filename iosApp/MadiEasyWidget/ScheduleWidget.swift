import SwiftUI
import WidgetKit

// Снимок пишет приложение (`refreshWidget()` в Platform.ios.kt) в общий контейнер
// App Group. Что показывать в какой момент, уже посчитано в Kotlin — здесь только
// раскладка по размерам. Поля — зеркало WidgetSnapshot.kt.

struct Snapshot: Decodable {
    let group: String
    let nowLabel: String
    let nextLabel: String
    let light: Palette
    let dark: Palette
    let entries: [Entry]
    // Нет в старых снимках – декодируются как nil.
    let validUntil: Int64?
    let expiredLabel: String?

    /// Снимок с единственной записью «Откройте приложение»: показываем, когда посчитанные дни кончились.
    var expired: Snapshot {
        let end = validUntil ?? 0
        let text = expiredLabel ?? ""
        let entry = Entry(at: end, day: "", week: "", lessons: [], focus: -1, ongoing: false, message: text, detail: nil)
        return Snapshot(group: group, nowLabel: nowLabel, nextLabel: nextLabel, light: light, dark: dark,
                        entries: [entry], validUntil: nil, expiredLabel: nil)
    }
}

struct Palette: Decodable {
    let primary, secondary, surface, onSurface, onSurfaceVariant, primaryContainer, onPrimaryContainer: Int64
}

struct Entry: Decodable {
    let at: Int64
    let day: String
    let week: String
    let lessons: [Lesson]
    let focus: Int
    let ongoing: Bool
    let message: String?
    let detail: String?
}

struct Lesson: Decodable {
    let time, subject, room, teacher: String
    let startAt, endAt: Int64
}

private func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }

/// App Group: при подписи бесплатным Apple ID xtool переименовывает группу,
/// поэтому настоящий id берём из своего профиля, как и приложение.
enum Store {
    static func groupId() -> String {
        if let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"),
           let data = try? Data(contentsOf: url),
           let text = String(data: data, encoding: .isoLatin1),
           let keyRange = text.range(of: "<key>com.apple.security.application-groups</key>"),
           let open = text.range(of: "<string>", range: keyRange.upperBound..<text.endIndex),
           let close = text.range(of: "</string>", range: open.upperBound..<text.endIndex) {
            return String(text[open.upperBound..<close.lowerBound])
        }
        return "group.su.spyme.madieasy"
    }

    static func load() -> Snapshot? {
        guard let dir = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: groupId()),
              let data = try? Data(contentsOf: dir.appendingPathComponent("widget.json")) else { return nil }
        return try? JSONDecoder().decode(Snapshot.self, from: data)
    }
}

struct WEntry: TimelineEntry {
    let date: Date
    let snapshot: Snapshot?
    let index: Int
    var entry: Entry? { snapshot.map { $0.entries[index] } }
}

struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> WEntry { WEntry(date: .now, snapshot: nil, index: 0) }

    func getSnapshot(in context: Context, completion: @escaping (WEntry) -> Void) {
        completion(timeline().first ?? placeholder(in: context))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<WEntry>) -> Void) {
        let entries = timeline()
        // Без снимка и с истёкшим ждём, пока приложение запишет новый и перезагрузит виджет: `.atEnd`
        // просил бы ленту снова и снова.
        let hasNext = entries.last.map { $0.date > Date() } ?? false
        completion(Timeline(entries: entries.isEmpty ? [placeholder(in: context)] : entries, policy: hasNext ? .atEnd : .never))
    }

    private func timeline() -> [WEntry] {
        guard let s = Store.load(), !s.entries.isEmpty else { return [] }
        let now = Date()
        // Снимок посчитан на ограниченный срок: после него «последняя запись» уже неактуальна.
        if let end = s.validUntil, end > 0 {
            if now >= date(end) { return [WEntry(date: now, snapshot: s.expired, index: 0)] }
            let current = s.entries.lastIndex { date($0.at) <= now } ?? 0
            return (current..<s.entries.count).map { i in
                WEntry(date: i == current ? now : date(s.entries[i].at), snapshot: s, index: i)
            } + [WEntry(date: date(end), snapshot: s.expired, index: 0)]
        }
        let current = s.entries.lastIndex { date($0.at) <= now } ?? 0
        return (current..<s.entries.count).map { i in
            WEntry(date: i == current ? now : date(s.entries[i].at), snapshot: s, index: i)
        }
    }
}

extension Color {
    init(argb: Int64) {
        self.init(
            .sRGB,
            red: Double((argb >> 16) & 0xFF) / 255,
            green: Double((argb >> 8) & 0xFF) / 255,
            blue: Double(argb & 0xFF) / 255,
            opacity: Double((argb >> 24) & 0xFF) / 255
        )
    }
}

/// Палитра приложения под текущую светлую/тёмную тему системы.
struct Colors {
    let p: Palette
    var background: Color { Color(argb: p.surface) }
    var text: Color { Color(argb: p.onSurface) }
    var muted: Color { Color(argb: p.onSurfaceVariant) }
    var accent: Color { Color(argb: p.primary) }
    var room: Color { Color(argb: p.secondary) }
    var highlight: Color { Color(argb: p.primaryContainer) }
    var onHighlight: Color { Color(argb: p.onPrimaryContainer) }
}

struct ScheduleView: View {
    let w: WEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        if let s = w.snapshot, let e = w.entry {
            let c = Colors(p: scheme == .dark ? s.dark : s.light)
            content(s, e, c).containerBackground(for: .widget) { c.background }
        } else {
            Text("MadiEasy").font(.headline).containerBackground(for: .widget) { Color(.systemBackground) }
        }
    }

    @ViewBuilder
    private func content(_ s: Snapshot, _ e: Entry, _ c: Colors) -> some View {
        let focus = e.lessons.indices.contains(e.focus) ? e.lessons[e.focus] : nil
        switch family {
        case .accessoryInline:
            if let l = focus { Text("\(start(l)) \(l.room) \(l.subject)") } else { Text(e.message ?? s.group) }
        case .accessoryCircular:
            VStack(spacing: 0) {
                if let l = focus {
                    Text(start(l)).font(.headline).minimumScaleFactor(0.6)
                    Text(l.room).font(.caption2).minimumScaleFactor(0.6)
                } else {
                    Image(systemName: "calendar")
                }
            }
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 0) {
                if let l = focus {
                    Text("\(l.time) · \(l.room)").font(.headline).lineLimit(1)
                    Text(l.subject).lineLimit(1)
                    status(s, e, l).font(.caption).foregroundStyle(.secondary)
                } else {
                    Text(s.group).font(.headline)
                    Text(e.message ?? "").lineLimit(2)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        case .systemLarge, .systemExtraLarge:
            VStack(alignment: .leading, spacing: 6) {
                header(s, e, c)
                if e.message != nil {
                    message(e, c)
                } else {
                    ForEach(Array(e.lessons.enumerated()), id: \.offset) { i, l in
                        row(s, e, l, i, c)
                    }
                    Spacer(minLength: 0)
                }
            }
        default:
            // Маленький — одна пара крупно, средний — две.
            VStack(alignment: .leading, spacing: 8) {
                header(s, e, c)
                if e.message != nil {
                    message(e, c)
                } else {
                    let count = family == .systemSmall ? 1 : 2
                    ForEach(Array(e.lessons.enumerated().dropFirst(e.focus).prefix(count)), id: \.offset) { i, l in
                        block(s, e, l, i, c, lines: count == 1 ? 3 : 1)
                    }
                    Spacer(minLength: 0)
                }
            }
        }
    }

    private func start(_ l: Lesson) -> String { String(l.time.prefix { $0 != "–" }) }

    private func header(_ s: Snapshot, _ e: Entry, _ c: Colors) -> some View {
        HStack {
            Text(s.group).font(.caption.bold()).foregroundStyle(c.accent).lineLimit(1)
            Spacer(minLength: 4)
            Text([e.day, e.week].filter { !$0.isEmpty }.joined(separator: " · "))
                .font(.caption2).foregroundStyle(c.muted).lineLimit(1)
        }
    }

    private func message(_ e: Entry, _ c: Colors) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Spacer(minLength: 0)
            Text(e.message ?? "").font(.subheadline.bold()).foregroundStyle(c.text)
            if let d = e.detail, !d.isEmpty {
                Text(d).font(.caption).foregroundStyle(c.muted).lineLimit(3)
            }
            Spacer(minLength: 0)
        }
    }

    /// «Сейчас · 24:13» — отсчёт до конца идущей или до начала следующей пары; тикает сам.
    @ViewBuilder
    private func status(_ s: Snapshot, _ e: Entry, _ l: Lesson) -> some View {
        if !e.day.isEmpty {
            Text(e.day)
        } else {
            let target = date(e.ongoing ? l.endAt : l.startAt)
            HStack(spacing: 4) {
                Text(e.ongoing ? s.nowLabel : s.nextLabel)
                if target > w.date {
                    Text(timerInterval: w.date...target, countsDown: true).monospacedDigit()
                }
            }
        }
    }

    private func block(_ s: Snapshot, _ e: Entry, _ l: Lesson, _ i: Int, _ c: Colors, lines: Int) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 6) {
                Text(l.time).font(.footnote.bold()).foregroundStyle(c.accent)
                if i == e.focus { status(s, e, l).font(.caption2).foregroundStyle(c.muted).lineLimit(1) }
                else if e.ongoing && e.day.isEmpty { Text(s.nextLabel).font(.caption2).foregroundStyle(c.muted) }
            }
            Text(l.subject).font(.subheadline).foregroundStyle(c.text).lineLimit(lines)
            HStack(spacing: 6) {
                Text(l.room).font(.footnote.bold()).foregroundStyle(c.room)
                Text(l.teacher).font(.caption).foregroundStyle(c.muted).lineLimit(1)
            }
        }
    }

    private func row(_ s: Snapshot, _ e: Entry, _ l: Lesson, _ i: Int, _ c: Colors) -> some View {
        let past = i < e.focus, focused = i == e.focus
        return HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .leading, spacing: 0) {
                Text(start(l)).font(.footnote.bold()).foregroundStyle(past ? c.muted : c.accent)
                Text(String(l.time.split(separator: "–").last ?? "")).font(.caption2).foregroundStyle(c.muted)
            }
            .frame(width: 44, alignment: .leading)
            VStack(alignment: .leading, spacing: 1) {
                Text(l.subject).font(focused ? .subheadline.bold() : .subheadline)
                    .foregroundStyle(focused ? c.onHighlight : past ? c.muted : c.text).lineLimit(1)
                HStack(spacing: 6) {
                    Text(l.room).font(.caption.bold()).foregroundStyle(past ? c.muted : c.room)
                    if focused { status(s, e, l).font(.caption).foregroundStyle(c.onHighlight) }
                    else { Text(l.teacher).font(.caption).foregroundStyle(c.muted).lineLimit(1) }
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 5)
        .background(focused ? c.highlight : .clear, in: RoundedRectangle(cornerRadius: 10))
    }
}

@main
struct ScheduleWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "MadiEasySchedule", provider: Provider()) { ScheduleView(w: $0) }
            .configurationDisplayName("MadiEasy")
            .description(NSLocalizedString("description", value: "Текущая и ближайшие пары", comment: ""))
            .supportedFamilies([
                .systemSmall, .systemMedium, .systemLarge,
                .accessoryInline, .accessoryCircular, .accessoryRectangular,
            ])
    }
}
