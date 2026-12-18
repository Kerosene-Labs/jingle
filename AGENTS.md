# Working on Jingle

Read [the design](docs/v1.md), [the implementation board](docs/implementation.md) and the applicable [Kindling notes](docs/kindling.md). Follow the board's ownership and handoff rules. Start with the earliest unblocked item for your assigned lead. Treat proposed commands as targets until the build exists. Use Java 21 and run `./mvnw clean verify` from the root. Follow [the documentation workflow](docs/contributing.md) in every change. Keep the guide, reference, executable examples and board in sync with implemented behavior. Verify documented commands and report any gaps. Local Kindling changes are authorized. Keep the upstream baseline and local changes documented.

When Arg or Kindling needs a capability, follow [the upstream workflow](docs/contributing.md#upstream-frameworks). Notify the maintainer before making or publishing upstream changes. Keep reusable behavior in the owning framework and Jingle policy in this repository.

<!-- difflex:begin -->
For engineering tasks, read the Difflex index at `~/.local/share/difflex/index.md` when present and follow relevant personal and repository lessons.
<!-- difflex:end -->
