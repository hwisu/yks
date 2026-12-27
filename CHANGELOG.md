# Changelog

## 0.2.23 — 2026-12-28

- Fixed document cleanup when a destroy listener throws. YKS now finishes closing the other root types and subdocuments, notifies document listeners, and releases event handlers before rethrowing the first failure.
- Kept Awareness updates flowing to peers when a change listener throws. Closing Awareness still sends the offline update if a destroy listener fails.
- Updated the experimental Yjs 14 interoperability tests to `@y/y` 14.0.0-rc.31. The cursor test now renders a captured set of content IDs after deletion. Refreshed both lib0 versions and the Yrs test dependency lockfile.

## 0.2.22 — 2026-12-20

- Fixed V1 and V2 synchronization when a full update contains both previously received text or array elements and new content. Overlapping updates now retain the new content even when an earlier update is still pending.
- Fixed undo after appending text and deleting it together with older text in one capture interval. Undo restores only the original text.
- Preserved character order across repeated undo and redo when separate edits deleted a middle character and its neighbors.
- Made Awareness encoding capture each client's state and clock together so a concurrent edit cannot give stale data a newer clock.
- Kept automatic Awareness heartbeats and expiry checks running after a listener throws. The scheduler logs the failure.
- Restored the dependency checksums needed to build YKS and the standalone consumer with an empty Gradle cache. Updated Gradle to 9.9.4 and the Yrs interoperability tests to 0.28.2.

## 0.2.21 — 2026-11-30

- Kept the original exception from `undoContentIds` when closing its temporary `UndoManager` also throws. The close failure is now attached as a suppressed exception instead of replacing it.
- Reformatted the Kotlin sources with ktlint in IntelliJ IDEA style, configured in `.editorconfig`. Public API and behavior are unchanged.
- Fixed kotlin-lsp project import. Dependency verification trusts the `-sources` and `-javadoc` jars it downloads, and test and benchmark sources compile in explicit API mode like the main sources.
- Hardened the workflows. Checkouts no longer persist credentials, release builds run without Gradle, npm, or Rust caches, and the release version reaches scripts through the environment.

## 0.2.20 — 2026-11-21

- Scoped undo and redo to individual items in mixed transactions. Undoing an edit to one shared type preserves edits to other types in the same transaction.
- Serialized local Awareness field edits and heartbeat refreshes. Concurrent JVM callers can add or remove distinct presence fields without losing each other's changes.
- Queued updates created inside `observeUpdates` callbacks. Listeners receive the original update before follow-up edits, including when a listener throws.
- Released GC protection when clearing undo history or discarding redo history. Deleted content needed for redo stays protected until the history is cleared.

## 0.2.19 — 2026-11-13

- Kept the children of a collected nested shared type as GC structs, as Yjs does, so a collected state encodes the structs Yjs encodes. Standard updates previously wrote those children as deleted items under an internal root name (`__yks_yjs_nested__:…`) when the type had arrived in a remote update, which created that root in Yjs peers, and `encodeStateAsUpdate` threw `UnsupportedYjsStandardUpdateException` when the type had been created locally. A document that loads a state written that way now reads those children as GC structs.
- Integrated an item whose parent type was already collected as a GC struct, and merged adjacent GC structs after collection.
- Collected deleted nested shared types without stack recursion. With garbage collection on, deleting about 40,000 nested types threw `StackOverflowError` after the deletion was applied and before its update was emitted, and the resulting state could not be loaded again.

## 0.2.18 — 2026-11-13

- Rejected clients, clocks, origins, and delete ranges above the JavaScript safe integer range in standard V1/V2 update decoding. A 14-byte update could previously be applied and leave the document unable to encode its state vector or a standard update. A length above that range is now refused instead of being kept for `*Lossless` encoding; local client ids above it still use the private envelope.

## 0.2.17 — 2026-11-10

- Updated the Yrs oracle to 0.28.1 while retaining all 15 byte-identical fixtures; added pending-update, UTF-16, cursor-restoration, and selective-history regressions alongside Yjs 13/14 checks.
- Rejected zero-length GC/Skip structs consistently across standard V1/V2 update APIs, including merge and conversion, while retaining empty-client no-ops. This is an explicit malformed-input restriction beyond the current Yjs decoders.
- Updated lib0 to 0.2.120 to avoid Node.js localStorage warnings and Gradle to 9.8.2 with a verified distribution checksum and regenerated wrapper.
- Updated the experimental Yjs 14 oracle to rc.29 and verified partial GC overlaps preserve the first update's content in V1/V2 merges and BlockSet insertion.
- Omitted insert-then-delete churn from document diffs and accepted a null renderer for plain, unattributed changes.
- Added a weekly advisory workflow, `cargo audit` and Gradle wrapper validation to CI and release verification, and followed OSV result pagination.

## 0.2.16 — 2026-10-12

- Replaced labeled collection iteration with explicit loops in struct, snapshot, delta, and renderer paths while preserving traversal order and skip behavior.
- Aligned the V2 string-stream decoder with the lib0 0.2.118+ view bounds check, rejecting overlong string declarations that upstream now rejects.
- Updated the build to Kotlin 2.4.21 and Gradle 9.8.1, with JUnit 6.1.3 and Rust 1.99.0 for verification.
- Preserved the released JVM ABI and Kotlin 2.3.21 compiler consumption through the patched Kotlin Gradle plugin, removing the legacy plugin affected by CVE-2026-53914.
- Updated the self-produced release artifact verification rule to 0.2.16 and made CI exercise release-version consumers.
- Extended the JVM dependency advisory check to test, build, and standalone-consumer artifacts, with regression coverage for consumer-only vulnerabilities.
- Updated the Yrs 0.28 oracle integration while retaining byte-identical fixtures and the Yjs 13.6.33 / Yjs 14 rc.28 wire targets.

## 0.2.14 — 2026-09-10

- Avoided JVM stack growth when decoding, encoding, copying, comparing, and hashing deeply nested list/map values.
- Added the optional process-wide `dev.yks.maxDecodedNestingDepth` decoder policy while preserving the default nesting compatibility.
- Removed redundant collection allocations and reused state-vector encoding logic without changing public APIs or wire formats.

## 0.2.13 — 2026-09-08

- Updated the experimental Yjs 14 oracle to rc.26 and added the Kotlin `Node` alias and accessors while retaining the `Type` ABI.
- Added rc.26 `$doc`, `$nodeAny`, and name-aware `$node` schema markers.
- Updated the opt-in renderer marker to `y:renderer` while preserving the stable `y:r` aliases.
- Fixed left-associated relative positions in deleted content retained by a renderer.
- Verified accepted nested suggestions retain attributes and child content against the rc.26 oracle.

## 0.2.12 — 2026-08-30

- Completed the opt-in v14 `Type` collection and attribute helpers, including renderer detach and snapshot-aware attribute reads.
- Preserved nested shared-type identity when v14 values are read from list/map data containers.

## 0.2.11 — 2026-08-24

- Added unchanged full-state V2 caching and defensive storage of mutable inputs.
- Optimized hot paths for text editing, remote apply, and update codecs.
- Preserved the public ABI and Yjs/Yrs wire compatibility.

See [Git tags](https://github.com/hwisu/yks/tags) for earlier versions.
