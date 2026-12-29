# First play with NearFuture

## Play solo

Keep the extracted source outside Starsector’s `mods` folder. Use your usual licensed Starsector installation and solo profile. You can stop here. No NearFuture build, account, wallet, host or STRATCOM service is required.

## Check compatibility

Compare the exact game version with the host’s profile. If you have Node 24, the [quick local check](runtime/README.md#quick-local-check) displays a short summary without uploading an inventory. If you don’t know the build, leave it unspecified. Even with zero diagnostics, `unknown / legacy-read-only` leaves the setup unapproved for a NearFuture campaign.

The RC8 and RC10 metadata examples describe different builds. Keep them separate. Both leave game launch and campaign authority disabled.

## Set up private or group play

**This ZIP has no join button.** You can try the [standalone North Gate exercise](../prototypes/north-gate/README.md) with synthetic crates on one computer. Native multiplayer still requires a separately reviewed trial.

Ask your host for the exact game, API, JVM and mod versions, the reviewed companion package, your assigned seat and an invitation. Confirm the host identity over a trusted channel and ask how the trial keeps both saves and autosaves separate. Stop on a mismatch, unverified join or missing isolation. Never send a license key, save or private pairing key in chat.

### How to verify each state

These are checks for separate capabilities. Actual multiplayer campaign play in Starsector remains unverified.

| State | Evidence to look for |
| --- | --- |
| Source downloaded | You can open this guide. No service is running because of the download. |
| Companion ready locally | The reviewed service reports a listening port. No peer has joined yet. |
| Verified registry view | The separate provider verifies the expected registry identity and current listing. If that evidence is absent, treat the view as unverified. This step is optional and independent of joining. |
| Peer connected | An authenticated join returns the intended match and current revision. After reconnect, check the same match and receipt. |
| Campaign running | The new disposable campaign is visibly running in Starsector. To verify multiplayer, also check the peer connection inside that campaign. |

## Explore STRATCOM and Market

Ask your STRATCOM operator for the separate private client, the expected provider and registry identities, your authorized seat and the intended group or room. If the operator cannot supply them, skip this step. No public Market address or account setup is bundled here.

Use the standalone view to check the listing, seat and intended recipient. Group membership alone grants no spending rights. A synthetic supplies delivery stays in rehearsal stock and cannot add cargo to your game.

If the provider is unavailable, the seat or offer differs, or payment is uncertain, stop. Keep the original order ID for recovery through the same provider. Do not buy again.

## Return to the game

Close the optional client. If you joined a disposable trial, exit it through the normal game menu and ask the host to close the trial. Keep its files and pending order IDs separate. Return to your usual installation and solo profile. No Market sign-out or wallet action is needed to play solo.
