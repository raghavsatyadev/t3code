param(
  [ValidateSet(
    "interactive",
    "working",
    "steps",
    "grouped",
    "approval_inline",
    "approval_steps",
    "input_yesno_inline",
    "input_yesno_steps",
    "input_long_inline",
    "input_long_steps",
    "input_multiselect",
    "done_steps",
    "done_auto",
    "clear",
    "all"
  )]
  [string]$Mode = "interactive",
  [string]$Serial = "",
  [string]$Package = "com.t3tools.t3code.preview",
  [int]$PauseSeconds = 4
)

if (-not $Serial) {
  $Serial = (adb devices -l | Select-String "SM_S938B|device " | ForEach-Object { ($_ -split "\s+")[0] } | Select-Object -First 1)
}
if (-not $Serial) {
  Write-Error "No connected Android device found. Pass -Serial <adb-serial>."
  exit 1
}

function Send-MockMode([string]$m) {
  adb -s $Serial shell am broadcast `
    -a expo.modules.t3agentnotifications.MOCK_TEST `
    -n "$Package/expo.modules.t3agentnotifications.AgentMockTestReceiver" `
    --es mode $m | Out-Null
}

$scenarios = @(
  @{ Mode = "working";            Desc = "1/12 Clean single-thread 'Working' card (no stale steps, no Open/Dismiss buttons)." },
  @{ Mode = "steps";              Desc = "2/12 3-state ProgressStyle bar: 2 green done + 1 half-filled blue live + 1 dim remaining." },
  @{ Mode = "grouped";            Desc = "3/12 WhatsApp-style grouped 2 active threads (expand the bundle to see each thread's own card)." },
  @{ Mode = "approval_inline";    Desc = "4/12 Approval WITHOUT steps -> reused main session card with direct Approve / Deny buttons." },
  @{ Mode = "approval_steps";     Desc = "5/12 Approval WITH steps -> amber live progress bar + separate Approve / Deny alert." },
  @{ Mode = "input_yesno_inline"; Desc = "6/12 Short options WITHOUT steps -> reused main card with 'Install now' (Recommended) first, then 'Skip'." },
  @{ Mode = "input_yesno_steps";  Desc = "7/12 Short options WITH steps -> purple live progress bar + separate 'Yes' (first) / 'No' alert." },
  @{ Mode = "input_long_inline";  Desc = "8/12 Long options WITHOUT steps -> reused main card with 'Quick popup' button (tap to open bottom sheet)." },
  @{ Mode = "input_long_steps";   Desc = "9/12 Long options WITH steps -> purple live progress bar + separate 'Quick popup' alert (tap to test)." },
  @{ Mode = "input_multiselect";  Desc = "10/12 Multi-select + multi-question 'Quick popup' (checkboxes + radio + custom answer field)." },
  @{ Mode = "done_steps";         Desc = "11/12 Finished WITH steps -> single 4/4 all-green card (no duplicate Finished alert)." },
  @{ Mode = "done_auto";          Desc = "12/12 Finished WITHOUT steps -> Android Auto MessagingStyle alert with T3 app icon, Reply + Mark as read." }
)

if ($Mode -eq "interactive") {
  Write-Host "Interactive T3 Code Notification Showcase on [$Serial]" -ForegroundColor Green
  Write-Host "Press Enter to advance to the next state (or Ctrl+C to stop).`n" -ForegroundColor DarkGray
  foreach ($s in $scenarios) {
    Send-MockMode "clear"
    Start-Sleep -Milliseconds 300
    Send-MockMode $s.Mode
    Write-Host "[$($s.Mode)] " -ForegroundColor Cyan -NoNewline
    Write-Host $s.Desc
    [void](Read-Host "  -> Press Enter for next")
  }
  Send-MockMode "clear"
  Write-Host "Showcase complete (notifications cleared)." -ForegroundColor Green
} elseif ($Mode -eq "all") {
  foreach ($s in $scenarios) {
    Send-MockMode "clear"
    Start-Sleep -Milliseconds 300
    Write-Host "[$($s.Mode)] $($s.Desc)" -ForegroundColor Cyan
    Send-MockMode $s.Mode
    Start-Sleep -Seconds $PauseSeconds
  }
} else {
  Write-Host "[$Serial] Triggering mock mode: $Mode" -ForegroundColor Cyan
  Send-MockMode $Mode
}
