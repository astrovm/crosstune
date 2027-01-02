import SwiftUI

/// A line in its parts, each under its reading, in as many rows as it takes.
struct ReadOver: View, Equatable {
  /// A part as it's drawn: what's been sung of it, and what's left.
  struct Part: Equatable {
    var sung: String
    var left: String
    var reading: String?
  }

  /// How large readings are next to the words they're over.
  private static let readings = 0.5

  /// Those of each unit stay on one row.
  let units: [[Ruby]]
  /// How many Unicode scalars of the line have been sung, when that's told apart.
  let sung: Int?
  /// The shade of what isn't left.
  let shade: Shade
  let letters: Double

  nonisolated static func == (one: Self, other: Self) -> Bool {
    one.units == other.units && one.sung == other.sung && one.shade == other.shade && one.letters == other.letters
  }

  var body: some View {
    Rows {
      ForEach(Array(Self.parts(of: units, sung: sung).enumerated()), id: \.offset) { _, unit in
        HStack(alignment: .bottom, spacing: 0) {
          ForEach(Array(unit.enumerated()), id: \.offset) { _, part in drawn(part) }
        }
      }
    }
  }

  private func drawn(_ part: Part) -> some View {
    VStack(spacing: 0) {
      if let reading = part.reading {
        Text(reading).font(.system(size: letters * Self.readings, weight: .medium)).foregroundColor(Shade.dim.color)
      }
      (Text(part.sung).foregroundColor(shade.color) + Text(part.left).foregroundColor(Shade.dim.color))
        .font(.system(size: letters, weight: .bold))
    }
  }

  /// The parts of each unit, cut where the song is. A space that ends one keeps its width, which it may lose as a plain one.
  nonisolated static func parts(of units: [[Ruby]], sung: Int?) -> [[Part]] {
    var ahead = sung ?? .max
    return units.map { unit in
      unit.map { ruby in
        let text = ruby.text.replacingOccurrences(of: " ", with: "\u{A0}").unicodeScalars
        let cut = text.prefix(ahead)
        ahead -= cut.count
        return Part(sung: String(cut), left: String(text.dropFirst(cut.count)), reading: ruby.reading)
      }
    }
  }
}

/// Puts one after another in as many rows as they take, those of a row on one foot.
struct Rows: Layout {
  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    Self.placed(sizes(of: subviews, in: proposal.width), in: proposal.width).size
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    let sizes = self.sizes(of: subviews, in: bounds.width)
    for ((subview, size), place) in zip(zip(subviews, sizes), Self.placed(sizes, in: bounds.width).places) {
      subview.place(at: CGPoint(x: bounds.minX + place.x, y: bounds.minY + place.y), proposal: ProposedViewSize(size))
    }
  }

  private func sizes(of subviews: Subviews, in width: CGFloat?) -> [CGSize] {
    subviews.map { $0.sizeThatFits(ProposedViewSize(width: width, height: nil)) }
  }

  /// Where each goes, by its size, in rows as wide as there's room for, and how much they all take.
  nonisolated static func placed(_ sizes: [CGSize], in width: CGFloat?) -> (places: [CGPoint], size: CGSize) {
    // What's measured to fill a row may come back a hair wider.
    let most = (width ?? .infinity) + 0.01
    var rows: [(width: CGFloat, height: CGFloat, held: [CGSize])] = []
    for size in sizes {
      if let last = rows.indices.last, rows[last].width + size.width <= most {
        rows[last].width += size.width
        rows[last].height = max(rows[last].height, size.height)
        rows[last].held.append(size)
      } else {
        rows.append((size.width, size.height, [size]))
      }
    }
    var places: [CGPoint] = []
    var foot: CGFloat = 0
    for row in rows {
      foot += row.height
      var start: CGFloat = 0
      for size in row.held {
        places.append(CGPoint(x: start, y: foot - size.height))
        start += size.width
      }
    }
    return (places, CGSize(width: rows.map(\.width).max() ?? 0, height: foot))
  }
}
