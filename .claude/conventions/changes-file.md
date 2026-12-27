# Recording changes in CHANGES.md

Record every change to this fork in `CHANGES.md` in the project root,
in the same piece of work that makes the change.

- Put the entry in one of the three sections: `## New features`,
  `## Changes and fixes`, or `## Misc` (build, CI, git and tooling).
- Give each feature or fix its own `###` heading, followed by a
  description of what changed and why. Say what was deliberately left
  unchanged where that is not obvious.
- Describe the current state compared with upstream. When a later
  change touches something that already has an entry, rewrite that
  entry instead of adding a second one.
- Mention test changes inside the entry of the change they belong to.

Exceptions: changes with no effect on behaviour, the interface, saved
data, the build, CI or tooling get no entry. That covers pure
refactors, test-only changes, and comment or formatting edits.

Why: The file is the complete record of how the fork differs from
upstream, used when merging the fork back.
