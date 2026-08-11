# ElytraArmored

Combine a chestplate and an elytra on an anvil; split them apart again on a grindstone.
Unlike most implementations, **the result looks like the chestplate**, so your armor trim
stays visible while you fly.

Paper **26.1+**.

## Build

```
mvn clean package
```

Output: `target/ElytraArmored-1.0.0.jar` → drop into `plugins/`. Needs JDK 25 to build and
Java 25 to run.

## How it works, and why the sprite is the chestplate

Most armored-elytra implementations keep the **elytra** as the base item and bolt armor
onto it with attribute modifiers. That's why they show elytra wings and lose your trim.

This one inverts it. Minecraft's `minecraft:glider` data component makes *any* equippable
item glide — it's the component the vanilla elytra itself uses. Attaching it to a
chestplate gives elytra flight while the item stays a real chestplate:

- its own sprite and equipped model, so **armor trims show normally**
- its own armor and toughness values, with no attribute modifiers to fake
- its own durability bar and its own repair recipe
- its own enchantments, which behave exactly as they always did

Paper exposes this directly:

```java
result.setData(DataComponentTypes.GLIDER);    // combine
result.unsetData(DataComponentTypes.GLIDER);  // split
```

Nothing is spoofed, so there are no client-side requirements and no resource pack. A
player without anything installed sees a normal trimmed chestplate that happens to fly.

## Using it

**Combine:** throw a chestplate and an elytra onto an anvil. They merge with an anvil clang
and a burst of flame particles, and the result drops on top of the block.

**Split:** throw the combined item onto a grindstone. It comes apart the same way, and both
items drop on top. The elytra comes back exactly as it went in — durability, enchantments,
custom name and all — because the whole original item is stored inside the combined one rather
than reconstructed from remembered fields. The flavour line is stripped from the chestplate at
the same time, so splitting leaves no trace.

This is the only way to combine and split; there is no anvil or grindstone GUI recipe, which
matches how Teak's Tweaks works. Both operations are free — there's no GUI to charge
experience through. Sound and particles can be turned off under `drop`.

## What the combined item is

It is your chestplate, unchanged, that can also glide. Nothing about the vanilla chestplate
experience is altered:

- **Its own enchantments**, working normally — Protection, Unbreaking, Mending, Thorns.
- **The enchanted glint**, because the enchantments are really there.
- **Its own durability bar**, starting wherever the chestplate was. The elytra's wear is not
  copied onto it.
- **Its own armor value, toughness and trim.**

The only addition is gliding, and the only cost is that flight spends the chestplate's
durability at one point per second of flight — at the elytra's Unbreaking rate, not the
slower-lasting armor one (see below).

> Order of operations note, in case you extend this: `ItemMeta` and the data component API
> are two views of the same item, and writing a component rebuilds the component map from the
> stack. Calling `setData` *after* `setItemMeta` throws the meta away — which silently dropped
> the enchantments, the glint and the damage value. The component is applied first and the
> meta write is always last.

## Durability and Unbreaking

Minecraft has two Unbreaking formulas, and which one applies depends on the item:

| | Chance a use spends durability | With Unbreaking III |
|---|---|---|
| Tools, and the elytra | `1/(level+1)` | 25% |
| Armor | `0.6 + 0.4/(level+1)` | 70% |

Because the combined item genuinely *is* a chestplate, vanilla applies the armor formula to
it — correctly. But that makes it wear **2.8x faster** than the elytra it replaced, which is
not what anyone expects from an item they fly in. (Implementations that keep the elytra as the
base item get the tool formula for free; that's the hidden cost of the chestplate approach.)

`durability.tool-unbreaking-formula` is on by default and fixes this. Vanilla has already
rolled the armor chance by the time the plugin sees the damage, so it rolls once more, keeping
the point with probability `tool / armor`. The two rolls compose to exactly the tool rate, so a
combined item lasts as long as the elytra did.

It applies to every source of wear, not only flight, so the item has one consistent durability
rule rather than a rate that changes depending on whether you were gliding at the time. Turn it
off for literal vanilla chestplate behaviour.

## Trade-offs worth knowing

**One durability bar.** The combined item is a chestplate, so flying and taking hits both
wear the same bar. Per the component's rules, one durability point is spent per second of
flight, and gliding stops working when the item is one point from breaking — the same
safety margin vanilla gives an elytra. This is the honest consequence of a single combined
item, not a bug.

**Elytra durability while combined.** The stored elytra doesn't wear at all while it's
inside the chestplate. With `drop.elytra-durability: preserved` that makes combining
a way to park an elytra in stasis. Set it to `proportional` and the elytra returns worn to
the same percentage as the chestplate. Neither setting can destroy it; it stops one point
short of breaking.

**Enchantments don't merge.** The combined item keeps the chestplate's enchantments; the
elytra's are stored and restored on splitting. This keeps the operation exactly reversible.
Since gliding now draws on the chestplate's durability, it's the chestplate's Unbreaking
and Mending that apply — which is coherent, just different from an elytra-based approach.

## Migrating from another armored elytra plugin

If your server already has armored elytras from Teak's Tweaks, Vanilla Tweaks, a datapack, or
another plugin, you can switch that feature off there and keep everyone's items working.
Those items are elytras with armor bolted on via attribute modifiers; when the plugin that
understands them is disabled, they become ordinary elytras carrying stray data.

This plugin detects them and rebuilds them as its own. Both halves are constructed fresh, so
the other implementation's attribute modifiers and bookkeeping are dropped — the armor value
now comes from a real chestplate, so none of it is needed. Durability, enchantments and custom
name carry across.

Conversion happens automatically on login (`compatibility.convert-on-join`) and when an item
turns up later out of a shulker box or trade (`compatibility.convert-on-click`), or on demand
with `/elytraarmored convert [player|all]`.

### Writing the detection rule

**Detection is configured, not hardcoded, and this is deliberate.** Every implementation marks
its items differently, and none of it is reliably documented — Teak's Tweaks' own issue tracker
describes their storage format as complicated. Rather than ship guesses that quietly fail,
the plugin gives you a way to read the answer off a real item:

```
1. Hold a legacy armored elytra.
2. /elytraarmored inspect
3. Every value a rule can match on is listed, labelled with its option name.
4. Copy the distinctive ones into compatibility.rules, then /elytraarmored reload.
5. Hold the item and inspect again — it now reports which rule matched.
```

> **Upgrading an existing install?** `config.yml` is never overwritten on update, so a config
> written before these rules existed still has an empty `compatibility.rules` section and
> nothing will convert. Delete `config.yml` and restart to regenerate it, or paste the rules
> block below into your existing file. The plugin logs a warning at startup when no rules are
> loaded.

**A rule now ships for Teak's Tweaks**, verified against a real item. It stores both originals
inside the elytra (`teakstweaks:chestplate_storage` / `teakstweaks:elytra_storage`), so the
plugin recovers the actual chestplate — material, trim, enchantments and name intact — and one
rule covers every armor tier:

```yaml
compatibility:
  rules:
    teaks-tweaks:
      material: ELYTRA
      pdc-keys: ['teakstweaks:armored_elytra']
      chestplate-from-pdc: 'teakstweaks:chestplate_storage'
      elytra-from-pdc: 'teakstweaks:elytra_storage'
      chestplate: diamond_chestplate      # fallback if storage can't be read
      chestplate-durability: proportional
```

For an implementation that does *not* store the originals, name a fixed material instead and
write one rule per tier:

```yaml
compatibility:
  rules:
    their-netherite:
      material: ELYTRA
      pdc-keys: ['someplugin:armored_elytra']
      name-contains: 'Netherite'
      chestplate: netherite_chestplate
      transfer-enchantments: true
      chestplate-durability: full        # or 'proportional'
```

Every condition you set must match; ones you leave out are ignored. A rule with no conditions
at all is refused, since it would convert every plain elytra on the server.

Stored items are decoded from any of the common encodings — Bukkit's item byte format, Java
serialization via `BukkitObjectOutputStream`, base64 of either, YAML, or a nested container of
fields — so it doesn't matter which one the other plugin picked.

If `inspect` shows a PDC key whose value doesn't print as a plain number or string — something
like `<312 bytes; a serialized item?>` or a nested `{...}` — that key is holding a stored item.
Point `chestplate-from-pdc` at it. The decoder accepts serialized bytes, base64, YAML, and
field-by-field containers, so it doesn't matter which form the other plugin chose.

The commented example in `config.yml` has correct option names but **placeholder values** —
verify them with `inspect` rather than copying blind.

## Commands and permissions

| Command | Effect |
|---|---|
| `/elytraarmored reload` | Re-read `config.yml` and the compatibility rules |
| `/elytraarmored info` | Show the current settings |
| `/elytraarmored inspect` | Dump the held item's matchable values, and which rule matches |
| `/elytraarmored convert [player\|all]` | Convert legacy items on demand |

- `elytraarmored.admin` — op by default, for the commands above.
- `elytraarmored.craft` — everyone by default; controls combining and splitting.

Alias: `/earmored`.

## Configuration

- `drop.anvil-combine` / `drop.grindstone-split` — enable each operation.
- `drop.elytra-durability` — `preserved` or `proportional`, described above.
- `drop.sound` / `drop.particles` — the feedback on a successful merge or split.
- `drop.check-interval-ticks` — how often loose items are polled; lower feels snappier.
- `allowed-chestplates` — restrict which chestplates qualify; empty allows all.
- `lore.enabled` / `lore.text` / `lore.color` — the tooltip line on combined items.
