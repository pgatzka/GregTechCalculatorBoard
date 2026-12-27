# Changes in this fork

Everything that differs from upstream version 2.4.4, kept up to date so
the fork can be merged back with full knowledge of what changed.

## New features

### Selectable grid size

The grid can be set to 4, 8, 16 or 32 px; before, it was fixed at 16 px
in the interface. A button on the "Enable Automatic Grid Snap" row of
the HUD settings tab shows the current size and cycles to the next one
(4, 8, 16, 32, then 4 again). The toolbar entry shows the live size,
for example "Grid Snap (8px): ON". The default stays 16 px.

`BoardSettings.GRID_SNAP_SIZES` and `cycleGridSnapSize()` are new. A
stored size outside the four values is kept until the button is
clicked, which moves to the next larger allowed size. A new test covers
the size cycle.

### Sizes follow the grid

The width and height of node cards, frames and sticky notes are always
rounded up to the next multiple of the grid size, whether or not grid
snap is on. Changing the grid size re-fits everything immediately.

`RecipeNode.snapCardSizeToGrid` does the rounding. The rounded size is
returned by `getCardWidth()` and `getCardHeight()` of `RecipeNode` and
by `getWidth()` and `getHeight()` of `CanvasGroupFrame` and
`CanvasStickyNote`.

Visible effect on existing boards: at the 16 px grid a standard card is
256 px wide instead of 245 px and up to 15 px taller, and frames and
notes grow by up to 15 px in each direction. Tightly packed elements
can touch or overlap. Positions are not rounded; they land on the grid
only when grid snap is on or Ctrl is held.

A new test checks the rounding for all four grid sizes. Expected pixel
values were updated to the rounded sizes in `NodeFlipTest`,
`RecipeNodeCompositionTest`, `InteractionScenarioTest`,
`BoardJsonSerializerTest`, `CanvasGroupFrameTest`,
`CanvasStickyNoteTest`, `SharedPoolEmbeddedPanelTest` and
`SharedPoolFoldedTest`.

### Auto ratio precision of 0.000001

Auto ratio computes fractional machine counts to six decimals instead
of four, which leaves smaller surpluses and deficits in the balanced
flow. The smallest possible count dropped from 0.0001 to 0.000001. New
tests cover the six-decimal rounding.

### Six-decimal count display

Counts are shown with up to six decimals, trailing zeros trimmed, so
the higher auto ratio precision is visible. This applies to the count
box on node cards, the compact card, the inspector, the shift-connect
message and the "Exact Count" tooltip.

Not changed: the count on cards embedded in a frame panel and the frame
totals still show two decimals, because their slots have a fixed width.

### Auto align

A new setting, off by default, arranges the open page in a
left-to-right flow on the grid. It is a checkbox "Enable Auto Align
(left-to-right layout)" in the HUD settings tab and an "Auto Align"
entry in the toolbar menu, translated in `en_us`, `ko_kr`, `ru_ru` and
`zh_cn`. Grid snap is unchanged and stays a separate setting.

While it is on, the page is arranged when the setting is switched on,
when the grid size changes, and after every recorded change, once a
drag or resize has ended. A card that is dragged therefore jumps back
into its computed place. The new positions are saved and synced like
any other move. Opening a page, undo and redo do not trigger it, and
changes made by other team members do not either.

The arrangement:

- Cards, junctions, pins and modules are placed in columns that follow
  the wires, producers on the left and consumers to the right. A
  producer without inputs sits directly left of its first consumer.
  Wires that close a loop are ignored when the columns are assigned.
- Within a column, elements are ordered to reduce wire crossings, and
  each column is centred vertically. Columns are 64 px apart and
  elements in a column 24 px, both rounded up to the grid.
- Groups that are not wired to each other are stacked top to bottom.
  Elements without any wire go in one row below them.
- The elements inside an expanded frame are arranged as one block. The
  frame is moved and resized to fit around them and takes part in the
  surrounding flow like a single card. Nested frames work the same way.
- Folded and embedded frames keep their size and move as one unit
  together with their hidden cards.
- Sticky notes and frames without nodes are not rearranged. They only
  move to the nearest grid point.
- The top left corner of the arrangement is the top left corner of the
  elements before, rounded to the grid.

Arranging an already arranged page changes nothing. One undo step takes
back a change together with the rearrangement it caused; switching the
setting on is an undo step of its own.

`AutoAlignLayout` in the new package `api.layout` computes and applies
the arrangement and returns the command for undo and redo.
`BoardSettings.isAutoAlignEnabled()` and `setAutoAlignEnabled()` are
new and stored as `autoAlignEnabled`. `HistoryManager.amendLast()` is
new and merges a follow-up into the latest command. `BoardScreen` runs
the arrangement from its tick. No hotkey was added.

New tests cover the left-to-right order on all four grid sizes, loops,
unwired cards, that a second run changes nothing, undo and redo, frames
as blocks, and saving the setting.

### Module pins added by hand

On the page inside a module, input and output pins can now be added by
hand. Before, a module only got the pins that grouping created for the
wires crossing its border.

- The right-click menu of the empty canvas has "Add Module Input Pin"
  and "Add Module Output Pin". The pin starts without a resource and
  takes the resource, and the rate, of the first port it is wired to.
- A wire dropped on empty canvas shows a fifth button in the quick-add
  marker. It adds a pin that is already bound to the port's resource
  and wired to it: an input pin for an input port, an output pin for an
  output port.

Both entries only appear on a module page. A pin with the default name
is renamed after its resource when it is bound. A pin without a
resource is no port of the module card yet. Adding a pin is one undo
step.

`BoundaryPinNode.bindIngredient`, `isBound`, `getPortStack` and
`setFlowRate` are new, as are `BoardScreen.isModuleSubPage`,
`addBoundaryPinAt` and `addBoundaryPinForWire`.

Not changed: the order of the ports on the module card still follows
the vertical position of the pins, so a pin added above others shifts
the wires on the parent page. Undoing a wire does not unbind the pin.

### Produce all and consume all for module pins

A module pin can be switched to follow the flow instead of setting it.
An input pin then produces whatever the machines ask for, and an output
pin consumes whatever its producers have left once every other consumer
is served. Such a pin never starves or throttles a machine, and auto
ratio runs as if the pin and its wires were not there.

The switch is in the right-click menu of the pin and in its inspector.
The pin card shows "IN ∞" or "OUT ∞", and the tooltip names the mode.
Switching it off keeps the rate the pin has at that moment. The switch
is an undo step and is saved as `passThrough` with the pin.

Pins added by hand start with the switch on, because they have no rate
of their own. Pins created by grouping keep a fixed rate, as before.

`PassThroughPinSolver` is new. `AutoRatioEngine.autoRatioFromAnchor`
takes the wires of these pins out of the graph for the solve and puts
them back in the same order; auto ratio started from such a pin does
nothing. `FixedPointEfficiencySolver.computeNodeEfficiencies` sizes
the pins before and after each solve. Several output pins on one port
share what is left equally, and a pin behind a junction is handled.

Not changed: the module card on the parent page shows the real flow as
before, and auto ratio on the parent page still counts every port.

New tests cover both pin directions, a pin behind a junction, two pins
on one port, auto ratio with and from such a pin, binding, unbound
pins on the module card, and saving, copying and undo. The inspector
height expected in `NodeInspectorPanelSubComponentTest` went from 240
to 280. The new texts were added to all four language files.

## Changes and fixes

### One shared count precision in the auto ratio solver

`AutoRatioEngine.COUNT_PRECISION` and
`AutoRatioEngine.roundFractionalCount` replace the scattered `0.0001`
rounding in the engine, the steady-state loop scaling and
`HarmonizedRatioOptimizer`.

Count comparisons in the bottleneck resolver, the relaxation solver,
the group auto ratio and the flow balance solver use the same
precision. Before, the solver stopped refining once counts differed by
less than 0.0001.

Not changed: rate thresholds (rates of 0.0001 or below still count as
zero), the target output rate dialog and frame or module scaling, which
still round counts to 0.0001.

### Count editor no longer truncates the count

Editing a count started from a two-decimal text, so opening and closing
the editor on a count such as 0.0833 could overwrite it with 0.08.
Editing now starts from the six-decimal value.

### Count editor applies small changes

A typed count is applied from a difference of 0.000001. Before, a
change smaller than 0.0001 was silently ignored.

### Count format independent of the system locale

The count is formatted with a decimal point regardless of the system
locale. The editor parses with a point, so a locale that formats with a
comma produced text the editor could not read back.

### Small grid sizes take effect for nodes

Dragging and resizing nodes forced a minimum grid of 16 px, even when a
smaller size was stored. That limit is removed, so 4 and 8 px work for
nodes. Frames and notes already used the configured size.

### Grid labels without a fixed size

The fixed "(16px)" was removed from the grid snap labels in the
settings and the toolbar, in `en_us`, `ko_kr`, `ru_ru` and `zh_cn`. The
toolbar adds the live size itself.

### Saved sizes stay independent of the grid

Save files keep the size that was set, not the size rounded to the
grid, so switching the grid size back restores the tighter fit and
existing saves load unchanged.

`RecipeNode.getStoredCardWidth()` and `getStoredCardHeight()` are new
and used by `RecipeNodeSerializer`. Frames and notes save their fields
directly, as before.

### Web export sizes match the game

`BoardJsonSerializer` rounds card heights to the grid the same way the
in-game layout does, and reads frame and note sizes through the rounded
getters, so exported sizes match what is drawn in the game.

### Frame and note hit areas follow the rounded size

The body, header and resize grip of frames and sticky notes are tested
against the rounded size, so the clickable areas match what is drawn.

### Embedded cards follow the grid

Cards embedded in a frame panel are sized to the grid like every other
card. Their height is rounded up to the grid and they are stacked with
the rounded heights, so they do not overlap. Their width is the largest
multiple of the grid that fits inside the frame.

When the cards do not fit, the frame grows: it is widened until the
narrowest allowed card fits, and its minimum height is computed from
the rounded card heights. `CanvasGroupFrame.embeddedCardHeight` is new
and shared by the frame layout and the web export. A new test checks
this for all four grid sizes.

### Frame margin of 8 px

The space between a frame border and its embedded cards is 8 px instead
of 6 px, so it lines up with the 4 and 8 px grids. The same 8 px is
used for the gap below the summary bar, the gap between embedded cards
and the gap below the "add recipe" button, which is inset by 8 px on
both sides. `CanvasGroupFrame.EMBEDDED_MARGIN` holds the value.

## Misc

### Dependencies from Modrinth

CoFH Core, Thermal Foundation, Thermal Expansion, Thermal Cultivation,
Create, Create New Age, AE2 and the JEI runtime are resolved from the
Modrinth maven instead of local folders, so the build works on a clean
machine. Each is pinned by a `*_modrinth_id` property in
`gradle.properties`.

The `start_fork` GTCEu variant and its LDLib still come from local
folders.

### Gradle wrapper 8.14.9

The wrapper was updated from 8.1.1 to 8.14.9, the newest release that
ForgeGradle 6 targets. The build now also runs on JDK 21 and 25.

### JaCoCo coverage

`gradlew test` writes an HTML and XML coverage report for the `main`
and `clipboard` source sets to `build/reports/jacoco/test`.

### CI build

`.github/workflows/build.yml` builds and tests on every push to `main`
and on pull requests, and uploads the mod jar as the `mod-jar`
artifact.

### Git setup

`gradlew` is marked executable, `.gitattributes` enforces LF line
endings (CRLF for `*.bat`), and `.gitignore` was trimmed to
`/.gradle/`, `/build/`, `/config/` and `/logs/`.
