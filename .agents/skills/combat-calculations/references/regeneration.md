# Natural regeneration and exhaustion

- Where all four `HumanEntity` rate accessors are available, `old-player-regen` owns the native rates. Snapshot the fields independently and restore only a field still matching OCM's last write. Foreign changes survive reload. Same-valued writes cannot be distinguished.
- Keep modern healing in the native event path so later cancellation and amount edits still apply. A missing native exhaustion event does not establish a creative-mode charge.
- The legacy path uses one shared eligibility timer and guarded owned SATIATED events. Apply owned costs through native `FoodMetaData.a(float)` to match legacy processing, including its creative behaviour. Cap the fast cost at 4 before 1.11 and 6 from 1.11 only when the exhaustion API is absent.
- Attribute exhaustion to the native food-processing and Bukkit dispatch stack. Nested or constructed foreign events remain foreign. The fallback observes eligibility before food processing and cannot perfectly identify foreign exhaustion additions at the cap of 40. Leave starvation timing native.

## Useful checks

- Use grounded fake players and native food ticks in `NativeRegenerationIntegrationTest` and `PlayerRegenIntegrationTest`. On 1.12 use the native connection phase so food processing follows scheduler corrections. Restore the fixture's connection when finished and measure intervals in server ticks.
- An artificial SATIATED event can cover listener routing but cannot establish a native exhaustion charge. Use the native fixture for interaction with external exhaustion changes. Exercise real lifecycle transitions where possible, and call the registered disable callback when stopping the plugin would stop the test harness.
