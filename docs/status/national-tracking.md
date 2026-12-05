# Lane national-tracking (2026-12-05)

Scope: Daily Tracking Dashboard and Performance Leaderboard of the national user, built as the vendor shows them (decisions D-NATTRACK-01..10 in DECISIONS.md).

| Part | Where | State |
|---|---|---|
| Backend | `backend/analytics/.../TrackingBoards.kt`, routes in `NationalDashboardApi.kt`, admission class READ, module `daily_tracking` | built, CI |
| Contract | 1.69.0: `getTrackingRouteBrandGrid`, `exportTrackingRouteBrandGrid`, `getLeaderboardPerformance`, `getLeaderboardByProduct` | built |
| Migration | V0417: `cfg.leaderboard.bar_amber_from` (60), `cfg.leaderboard.bar_blue_from` (80); docs/24 s9.5 rows | built |
| Web | `/daily-tracking`, `/leaderboard`, BFF `/api/bff/tracking/xlsx`, menu tree, mock, Vitest, e2e | built |
| Old page | route buckets with take-action notes moved to `/daily-tracking/routes` | kept for TSO tests |
| N5 re-capture | Breakdown opens on Memo; sales "i" reads Total Target | built |
