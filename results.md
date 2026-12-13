| Flow | Result | Time | What broke |
|---|---|---|---|
| t01_firstLaunch_permissions_andRecording | pass | 67s |  |
| t02_noteScreen_andPlayer | FAIL | 27s | java.lang.AssertionError: Problems: [tapping the 0:12 mark jumps there (at 1000 ms)] |
| t03_stillToDo_andCheckboxes | pass | 37s |  |
| t04_agreements_andSpeakerNames | pass | 32s |  |
| t05_lightAndDarkThemes | pass | 36s |  |
| t06_configChange_duringPlayback | FAIL | 29s | java.lang.AssertionError: Problems: [rotating stopped playback, rotating moved playback back to 0ms (was 1000ms)] |
| t07_makeNotes_whisperTiny | pass | 42s |  |
| t08_summaryModel_agreementsSummaryTodos | pass | 357s |  |
