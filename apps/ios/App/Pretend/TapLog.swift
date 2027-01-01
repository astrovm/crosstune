import Foundation

// Only to find out where a tap is lost. Not to be merged.
func tapLog(_ said: String) {
  guard let file = fopen("/tmp/taps.log", "a") else { return }
  fputs(String(format: "%.3f app ", Date().timeIntervalSince1970) + said + "\n", file)
  fclose(file)
}
