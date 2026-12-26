# Crosstune agent guide

Crosstune opens music links in the listener's preferred app and shows lyrics. [CONTRIBUTING.md](CONTRIBUTING.md) is the maintained source for builds, checks and releases. The pages below add only what is easy to get wrong.

## Constraints

- An uncertain match opens a search. Never guess the song.
- No accounts, analytics or ads. Audio stays on the device. A change to what leaves the device needs the [privacy updates](CONTRIBUTING.md#design-and-privacy).
- The repository is public. Keep lyrics, audio, crawled pages, reports and sign-in data out of Git.
- `docs/` is the published website. Change `site/` and rebuild. Add no other files there.
- Leave the `third_party/` submodules as they are.
- Fix a warning or a lint finding. Do not silence it.
- A green run can contain skipped tests. Read [testing](agents/testing.md) before you report a result.
- Some merges publish. See [architecture](agents/architecture.md#merges-that-publish).

## Pages

- [GLOSSARY.md](GLOSSARY.md): terms and misleading synonyms.
- [agents/domain.md](agents/domain.md): rules that must hold.
- [agents/architecture.md](agents/architecture.md): parts, entry points, cross-client impact.
- [agents/testing.md](agents/testing.md): fast check, full check, skip traps, device-only checks.
- [agents/issue-tracker.md](agents/issue-tracker.md): issues and pull requests.
- [agents/triage-labels.md](agents/triage-labels.md): labels in use.
