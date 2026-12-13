; RizeTune installer hooks (bundle > windows > nsis > installerHooks), shared by both editions.
; Tauri includes this file near the top of its installer.nsi, before the pages are declared, so the MUI_* defines
; below customize those pages. Their texts are language strings set in PortugueseBR.nsh and English.nsh
; (customLanguageFiles), next to this file.

; Tauri's script fills the setup exe's version info but not its company: show the publisher in Properties > Details
; (same as bundle > publisher; MANUFACTURER is not defined yet at this point of the script).
VIAddVersionKey "CompanyName" "Pokeralho"

; Welcome page: short and plain, instead of the stock "close all other applications" paragraph.
!define MUI_WELCOMEPAGE_TEXT "$(rtWelcomeText)"

; License page: the GPL is not a contract to accept, so the page is informative and moves on with "Next"
; instead of "I Agree" (and no "you must accept the agreement" line).
!define MUI_LICENSEPAGE_TEXT_TOP "$(rtLicenseTop)"
!define MUI_LICENSEPAGE_TEXT_BOTTOM "$(rtLicenseBottom)"
!define MUI_LICENSEPAGE_BUTTON "$(^NextBtn)"

; Finish page: the stock "Run <app>" checkbox (checked by default), worded for people.
!define MUI_FINISHPAGE_RUN_TEXT "$(rtRunApp)"

; Uninstall confirmation: say up front that the music itself is never touched. Below this text Tauri adds its
; "delete app data" checkbox (unchecked by default, so settings and the library are kept unless asked).
!define MUI_UNCONFIRMPAGE_TEXT_TOP "$(rtUninstallTop)"

; The publisher used to be "RizeTune contributors". Tauri's script remembers the install folder under
; HKCU\Software\<publisher>\<product> and reads it there to restore the folder and to run the previous version's
; uninstaller on upgrade ("Uninstall before installing"); with the key missing that uninstall would fail with
; "Unable to uninstall!". So, when the GUI starts (the in-app updater runs the installer in passive mode, which
; has a GUI too), carry the old key over and restore the folder, as Tauri's RestorePreviousInstallLocation does.
; This file is included before Tauri defines PRODUCTNAME and MANUFACTURER, so the function uses the product name
; at run time ($(^Name)) and spells the new publisher out: keep it in sync with bundle > publisher.
!define MUI_CUSTOMFUNCTION_GUIINIT RtMigratePublisherKey
Function RtMigratePublisherKey
  ReadRegStr $0 SHCTX "Software\Pokeralho\$(^Name)" ""
  ReadRegStr $1 SHCTX "Software\RizeTune contributors\$(^Name)" ""
  ${If} $0 == ""
  ${AndIf} $1 != ""
    WriteRegStr SHCTX "Software\Pokeralho\$(^Name)" "" $1
    ; only if .onInit fell back to the default folder (not when /D= chose one)
    ${If} $INSTDIR == "$LOCALAPPDATA\$(^Name)"
      StrCpy $INSTDIR $1
    ${EndIf}
  ${EndIf}
FunctionEnd

!macro NSIS_HOOK_POSTINSTALL
  ; the new key now holds the folder: drop the old publisher's
  DeleteRegKey SHCTX "Software\RizeTune contributors\${PRODUCTNAME}"
  DeleteRegKey /ifempty SHCTX "Software\RizeTune contributors"
!macroend
