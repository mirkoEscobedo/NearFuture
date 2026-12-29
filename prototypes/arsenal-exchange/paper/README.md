# Arsenal Exchange r1 · Paper

Private synthetic prototype using original block geometry. The layout is a provisional Arsenal blockout. Java 21 and Paper 1.21.4 are the build targets. The pinned compile-only API is `1.21.4-R0.1-20250925.065901-231`.

## Build and headless checks

From this directory, run `./build.ps1 -Test -Tools <dependency-directory>` in PowerShell with the [pinned compile-only dependencies](../tools/DEPENDENCIES.md). The script compiles core and test classes, verifies the sibling `tools/SHA256SUMS`, and builds `build/arsenal-exchange-r1.jar`. The jar contains the plugin's classes and resources. Use `./build.ps1 -CoreOnly -Test` for the server-independent Java engine and spool checks.

Run `./verify-station.ps1` after a build to replay the real Java and Python file exchange, including a cut spool, a withheld commit reply, duplicate retry and stale replay. Each test run writes a fresh private directory and transcript under the build directory. Use the same explicit output directory for both scripts if you override its default location.

The production ledger and spool can run in a plain Java 21 process after either build. Run one action per invocation with private paths on a local disk.

```powershell
$java = (Get-Command java -CommandType Application).Source
& $java -cp ./build/core-classes exchange.test.Headless $paperState $privateSpool poll
& $java -cp ./build/core-classes exchange.test.Headless $paperState $privateSpool solo
& $java -cp ./build/core-classes exchange.test.Headless $paperState $privateSpool poll
```

Use a fresh parent directory and sibling paths for `$paperState`, `$privateSpool` and station state. The Java runner creates its state directory. Create the spool separately. The live plugin and headless runner each need their own state directory and should use separate spools. The headless commands are `show`, `poll`, `solo`, `solo-claim`, `solo-bypass`, `solo-unload`, `split`, and `script-close`. For an actual station exchange, start the station, poll 041, close North Gate at the station and poll 042. Next run the local delivery action and poll again to publish its report. Run the station's `process-once` then poll Java for 043. `solo-claim`, `solo-bypass` and `solo-unload` allow cutting the spool between route stages. Every invocation restores the ledger before acting.

## Private disposable server

Use an already-authorized, isolated Paper 1.21.4 environment on Java 21 with a fresh disposable server root. Keep accounts, existing server roots and existing world directories out of this setup. Place the plugin jar under that root's `plugins/` directory. Create `plugins/ArsenalExchange/config.yml` or use the plugin's generated default.

```yaml
demo-enabled: true
file-exchange: false
```

Set these values in the disposable server's `server.properties` before starting it.

~~~properties
server-ip=127.0.0.1
online-mode=true
~~~

The packaged defaults disable both options. With the demo enabled, the plugin creates and owns `arsenal_exchange_r1_demo` under Paper's world container. A marker pair binds the world directory to this plugin data directory. Both markers are needed when restoring the world. The plugin refuses to adopt a loaded world or a pre-existing directory without its matching marker. First-time players on the disposable server are placed on the Arsenal approach. The game loop uses ordinary walking and right-click interactions.

For the private Station link, change `file-exchange` to `true` while the server is stopped and create a local directory at `<disposable-server>/plugins/ArsenalExchange/spool`. Supply that exact directory to the separate station process and store station state outside it and outside the Paper state directory. Paper keeps the local ledger and pending report intent under `plugins/ArsenalExchange/state`. Keep the immutable handoff outside all runtime directories and use one Paper instance and one station instance per spool. The exchange carries only `bulletin.json`, `report.json`, and `receipt.json`. Its files are bounded at 1,024 bytes including one final LF.

With the station link disabled, the board starts in scripted replay mode at 041. Walking through the threshold triggers scripted closure at 042. A completed local delivery can remain pending indefinitely. The board advances to 043 only after file exchange delivers both the matching bulletin and receipt. To switch an existing scripted run to the station path, have the station independently reach 042 first.

## Play route

1. Walk straight from the exterior spawn, under the moving freight line, and through the lit Arsenal emblem. The matching emblem marks the interior side. Follow the balcony to either staircase.
2. On the floor by the trading pit, right-click either dispatch desk for the current instructions. The hanging board shows the active revision, event, gate, fictional index, work and unloaded quantity.
3. At 042, take a freight yard door. At yellow Depot A, right-click for eight crates solo or crouch and right-click for three. At blue Depot B, a second player right-clicks for five. Your action bar lists the reserved quantity and destination. Expired claims return to their depots after three minutes and completed unloads stay recorded.
4. Follow the marked east path through the illuminated arch and right-click the freight bypass control. Follow the path west to the receiving bay and right-click to unload. Return by the same east path and either staircase.
5. The ledger records completion when eight crates have arrived. After a validated 043, the gate stays closed, the fictional index is 106, the receiving light illuminates and the board and receiving caption show `north-gate-arrival-043`. The bell is tied to the first saved arrival transition. Reopening the ledger restores the light and captions silently.

To stop, shut down the disposable server and station. For a restart, keep both ownership markers, the demo world, plugin state and station state. To discard the entire run, remove the disposable server root and that run's dedicated private station state after verifying their locations. A fresh run uses fresh state and a fresh spool.

No game server or client is required for compilation and headless checks. Player traversal and live rendering still require an authorized disposable Paper run.

## Typed lifecycle regression

Run the following command using the same pinned compile-only tools.

    ./verify-restart.ps1 -Tools <dependency-directory>

The runner builds the source, then enables and disables the plugin in three fresh JVMs with a typed Paper server, scheduler, player and display doubles. It verifies a saved shipment while 042 is pending, one arrival and bell request on the matching 043 receipt after restart, and a quiet cold start while the spool is absent. The station commit is modeled by a disposable fixture file here. The Java–Python rehearsal separately uses the actual station.
