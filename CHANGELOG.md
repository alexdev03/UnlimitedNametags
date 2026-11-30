# Changelog

## Unreleased

### Breaking changes

- **`settings.yml` schema v3**: TEXT `DisplayGroup.lines` is now a list of structured rows (`text` + optional `when`) instead of raw strings. This allows multiple conditional text lines to remain part of the same text display entity. Existing v2 YAML is migrated on load from `lines: ["foo"]` to `lines: [{text: "foo"}]`; Java API integrations that instantiate `Settings.DisplayGroup` must pass `List<Settings.NametagLine>`.
- **Gradle / Maven modules**: new **`api-paper`** artifact (`unlimitednametags-api-paper`) for Paper/Bukkit API (`UNTPaperAPI`, `Formatter`, `UnlimitedNameTagsInstancePaper`, `UntNametagManagerPaper`, …). **`api`** is UUID + Adventure only (no Paper). Addon projects should use **`compileOnly`** on **`unlimitednametags-api-paper`** instead of **`unlimitednametags-api`** alone when using `Player` or `UNTPaperAPI`.
- **Service interfaces** on **`api`** use **`UUID`** instead of **`Player`** (`UntNametagManager`, `UntVanishManager`, `UntConditionalManager`, `VanishIntegration`, `HatHook`). Paper convenience overloads live on **`api-paper`** (`*Paper` interfaces with `default` methods).

### Added

- **ITEM display custom sources**: `DisplayGroup` accepts either `customModelData` or `itemModel` on `itemMaterial`; when Nexo is enabled, `nexoId` resolves the complete Nexo item. The previous Java constructor remains binary-compatible.
- **Per-line TEXT visibility**: each `NametagLine` can define `when` (JEXL, PlaceholderAPI-expanded) in addition to the group-level `DisplayGroup.when`. The group-level condition is evaluated first; then each line condition decides whether that line contributes to the final multi-line component.
- **`common` packet core**: `PacketNameTag`, package-private `TextPacketNameTag`, `ItemPacketNameTag`, `BlockPacketNameTag`, `TextNametagSupport` (UUID + PacketEvents/EntityLib, no Bukkit). Platform bridges: `NametagRuntime`, `NametagPlatformBridge`, `NametagMaterialBridge` with Bukkit implementations in **`paper`**. **`paper`** exposes thin `PaperTextPacketNameTag` / `PaperItemPacketNameTag` / `PaperBlockPacketNameTag` (extend common types, implement `PaperNametagRow`) and **`PacketNameTags.create(...)`** for `UNTPaperAPI` / `Player` APIs.

### Fixes

- **Folia / Canvas tick threads**: no longer wait on the nametag lifecycle lock when a player starts tracking another player. The refresh after a track is queued and served by the next refresh sweep (or run asynchronously for relational and compact-stack groups).
- **Folia spawn show**: the nametag show after a player spawn now runs on the viewer's entity scheduler instead of the Folia global region tick.
- **Duplicate show**: the nametag is shown once per track (after the owner spawn reaches the viewer) instead of twice.

### Changed

- **API behaviour**: `PlayerNametagShowEvent` / `PlayerNametagVisibilityEvent` no longer fire for the early refused show attempt on track. `PlayerNametagRefreshEvent` for a newly tracking viewer may fire up to one refresh interval later and off the main thread. `UntNametagManager.updateDisplay(UUID, UUID)` still refreshes synchronously.
- **Stale sessions**: `refresh(Player, boolean)` and `swapNametag(Player, NameTag)` now ignore a `Player` object that is no longer the registered online session (e.g. captured before a quit or rejoin), so they cannot re-create rows for a departed player.

### Performance

- **Nametag resolution**: no longer runs permission checks when an override is set.

## 2.0.0

### Breaking changes

- **`DisplayGroup.modifiers` removed** (2.0.x): Row visibility is **only** **`when`** (JEXL, PAPI-expanded). Replace lists like **`global` / `conditional` / `when`** modifiers with a single **`when:`** on the group. **`UntConditionalManager.evaluateExpression(Settings.ConditionalModifier)`** removed — use **`evaluateCondition(String)`**.
- **`lines` for ITEM/BLOCK**: Ignored at runtime (always empty internally). Use **`itemMaterial`** / **`blockMaterial`** only; omit **`lines`** in YAML. On load, **`SettingsYamlMigrator`** strips **`modifiers`** and drops **`lines`** on ITEM/BLOCK groups.
- Merged [PR #61](https://github.com/alexdev03/UnlimitedNametags/pull/61): one text-display entity per **lines group** (per-group background, scale, `yOffset`).
- **Config**: `NameTag` no longer has a single `background` / `scale`; each **`DisplayGroup`** carries `background`, `scale`, and `yOffset`. YAML list key is **`displayGroups`**. Update `settings.yml` accordingly; **`SettingsYamlMigrator`** renames the obsolete dev-only key `linesGroups` → `displayGroups` on load (same **`configVersion` 2**).
- **`UNTAPI.getPacketDisplayText(Player)`** returns `Collection<? extends UntNametagDisplay>` (was `Optional<PacketNameTag>` before 1.x multi-entity work).
- **Gradle**: multi-module layout — `common`, `api`, `api-paper`, `paper`. The runnable jar is `:paper:shadowJar` → `target/UnlimitedNametags.jar`.
- **`UNTAPI`** / **`UNTPaperAPI`** and **`Settings`** types use **`UnlimitedNameTagsInstance`** / **`UnlimitedNameTagsInstancePaper`** where applicable; **`Formatter`** lives in **`api-paper`**.
- **Forced nametag** API applies only to the **first** line-group display (avoids duplicating text on every stacked entity).

### Fixes (vs. raw PR branch)

- Stable **ordering** of displays per player (`CopyOnWriteArrayList` per UUID) so line groups map 1:1 to entities.
- **`setNametagSeeThrough`** applies override correctly.
- **`NameTag.withDisplayGroups(UnaryOperator)`** uses a materialized list (no lazy Guava transform).
- **Passenger packet** ordering: vanilla passengers sorted, then nametag entity IDs in line order.
- **`sendPassengersPacket`** guard when the display is removed.
- **Display animations not visible on clients**: Text/item/block display meta uses **`notifyAboutChanges(false)`** (EntityLib), so translation/rotation/scale from **`applyDisplayTransform`** (including the async animation tick) did not generate entity metadata packets. **`PacketNameTag`** now calls **`refresh()`** after applying the transform so viewers see motion.
- **`/unt reload`** applies **per-row billboard** from each **`DisplayGroup`** (optional **`billboard`**) instead of forcing the global default on every entity.

### Added

- **Through-wall nametag dimming** (optional): `obscuredNametagThroughWalls` uses the server’s line-of-sight check (`Player#hasLineOfSight`) on a configurable interval on the **main/region thread** (required for a correct ray trace). Viewers without clear sight to the nametag owner (within `obscuredNametagMaxDistance`) get `obscuredNametagOpacity` and forced text-display `seeThrough` so the tag can read through geometry. Tuning: `obscuredNametagCheckInterval` (ticks), `obscuredNametagMaxDistance`, `obscuredNametagOpacity` (same byte range as `sneakOpacity`).
- **Cleaner YAML**: ConfigLib `outputNulls(false)` — optional fields are omitted instead of `key: null` (same for `advanced.yml`). Migrator dumps without null map entries.
- **YAML robustness**: `placeholdersReplacements` entries are normalized before ConfigLib loads: YAML 1.1 parses unquoted `Yes`/`No` as booleans — they are rewritten as strings (`true`→`Yes`, `false`→`No`) to match `PlaceholderReplacement`. Prefer quoted keys in YAML, e.g. `placeholder: "Yes"`.
- **`settings.yml` versioning**: root `configVersion` was introduced (`2` = structured nametags with **`displayGroups`**). On load/reload the plugin runs **`SettingsYamlMigrator`**: backs up to `settings.yml.backup-<epoch>.yml`, migrates **v1** (legacy flat `lines` / `background` / `scale`) → **`displayGroups`**, normalizes obsolete YAML key **`linesGroups`** → **`displayGroups`** when present, then rewrites the file if needed. Files without `configVersion` use legacy detection (flat `lines` on a tag).
- **`DisplayGroup.background` optional** in YAML: omit the key for a disabled transparent default (handy for item/block-only rows). Code uses `effectiveBackground()` when reading.
- **Redundant default `background`**: A disabled **`type: integer`** block with RGB `0`, `opacity: 0`, and `shadowed: false` (any `seeThrough`) is treated like a missing key — `DisplayGroup`’s compact constructor clears it to `null`, and **`SettingsYamlMigrator`** removes that YAML block on load so the file stays minimal. The fallback **`effectiveBackground()`** for omitted rows now uses **`seeThrough: true`** (was `false`), matching typical “transparent text” configs.
- **Implementation**: `PacketNameTag` is an abstract base in **`common`**; text/item/block subclasses are package-private there. On the server, use **`PacketNameTags.create(plugin, player, displayGroup)`** in the **`paper`** module (not `new PacketNameTag(...)`).
- **Item display** and **block display** per display group: set `displayType` to `ITEM` or `BLOCK` on a **`DisplayGroup`**, with optional `itemMaterial`, `blockMaterial`, and `itemDisplayMode` (e.g. `HEAD`, `GROUND`, `FIXED`). Material strings support PlaceholderAPI; if `itemMaterial` / `blockMaterial` is omitted, defaults to **`STONE`**. When **`when`** hides the group, item/block content is cleared like empty text.
- **API**: **`UNTAPI.setNametagDisplayGroups`** replaces **`setNametagLines`** (deprecated, removal in a future release).
- **`UnlimitedNameTagsPlugin`**, **`UntNametagManager`**, **`UntVanishManager`**, **`UntConditionalManager`**, **`UntNametagDisplay`** for compile-only integration against the `api` artifact.
- **`formatTextForNametag`** on the plugin interface (MiniPlaceholders when present).
- **Row conditions**: optional **`when`** on each **`displayGroups`** entry (single JEXL string; PAPI-expanded).
- **Per-`displayGroups` entry animations** (optional `animation`): **`rotate`** (axis `Y` / `X` / `Z` / `XYZ`), **`bob`** (vertical sine), **`dvd_bounce`** (2D box bounce in local XZ), **`pulse_scale`**, **`wiggle`**, **`orbit`**. Each type has tunable fields plus shared **`enabled`**, **`speed`**, and optional **`customProperties`** (`Map<String, String>` for add-ons). Applies to text, item, and block display rows.
- **Animation tick interval**: root **`displayAnimationInterval`** (ticks between pose updates; default **1**). Set to **0** to use **`taskInterval`** (same cadence as placeholder refresh). Per row, optional **`animationInterval`** overrides the global value.
- **Custom animations (API)**: YAML **`animation.type: custom`** + **`id`**, or **`NametagDisplayAnimations.custom(id)`** from code. Register **`NametagCustomAnimationHandler`** with **`UNTPaperAPI.registerNametagCustomAnimation`**. Pose via **`NametagAnimationTarget`** in **`api-paper`** (on packet rows; use **`instanceof`** on **`UntNametagDisplay`**).
- **`DisplayGroup.lines`**: only for **TEXT** rows. **`NametagDisplayAnimations`** + **`UNTAPI.setNametagDisplayGroupAnimation`** / **`clearNametagDisplayGroupAnimation`** for programmatic animation changes.
- **Optional `billboard` per `DisplayGroup`**: **`CENTER`**, **`HORIZONTAL`**, **`VERTICAL`**, **`FIXED`** — overrides root **`defaultBillboard`** for that stacked row only. **`DisplayGroup#effectiveBillboard(Settings)`** resolves the constraint.

### Config migration (conditions)

**Before (`modifiers`):**

```yaml
modifiers:
  - type: conditional
    parameter: "%vault_eco_balance%"
    condition: ">"
    value: "1000"
```

**After (group-level `when`):**

```yaml
when: "%vault_eco_balance% > 1000"
```

**After v3 (line-level `when` inside one text display):**

```yaml
lines:
  - text: "Rich Player"
    when: "%vault_eco_balance% > 1000"
```
