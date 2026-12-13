| Flow | Result | Time | What broke |
|---|---|---|---|
| t09_voiceLab_kokoro | pass | 100s |  |
| t01_firstLaunch_permissions_andRecording | pass | 35s |  |
| t02_noteScreen_andPlayer | pass | 21s |  |
| t03_stillToDo_andCheckboxes | pass | 19s |  |
| t04_agreements_andSpeakerNames | pass | 14s |  |
| t05_lightAndDarkThemes | pass | 25s |  |
| t06_configChange_duringPlayback | FAIL | 24s | java.lang.AssertionError: Problems: [rotating stopped playback, rotating moved playback back to 0ms (was 1000ms)] |
