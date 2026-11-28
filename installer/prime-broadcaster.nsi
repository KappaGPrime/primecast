; Prime Broadcaster - installazione automatica del plugin per OBS Studio (Windows)
; Compilato su GitHub Actions con NSIS: makensis -DVERSION=x.y.z -DPAYLOAD=... -DOUTFILE=...

Unicode true
SetCompressor /SOLID lzma

!ifndef VERSION
  !define VERSION "0.0.0"
!endif
!define NAME "Prime Broadcaster"
!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\PrimeBroadcaster"

Name "${NAME} ${VERSION}"
OutFile "${OUTFILE}"
RequestExecutionLevel admin
ShowInstDetails nevershow
BrandingText "${NAME} ${VERSION}"

VIProductVersion "${VERSION}.0"
VIAddVersionKey /LANG=1040 "ProductName" "${NAME}"
VIAddVersionKey /LANG=1040 "FileDescription" "Installazione del plugin Prime Broadcaster per OBS Studio"
VIAddVersionKey /LANG=1040 "FileVersion" "${VERSION}"
VIAddVersionKey /LANG=1040 "ProductVersion" "${VERSION}"
VIAddVersionKey /LANG=1040 "CompanyName" "KappaGPrime"
VIAddVersionKey /LANG=1040 "LegalCopyright" "GPL-2.0"

!include "MUI2.nsh"
!include "LogicLib.nsh"

!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "Prime Broadcaster ${VERSION}"
!define MUI_WELCOMEPAGE_TEXT "Questo programma installa il plugin Prime Broadcaster dentro OBS Studio, nella cartella giusta.$\r$\n$\r$\nSe OBS è aperto ti chiederò di chiuderlo.$\r$\n$\r$\nPremi Avanti per continuare."
!define MUI_FINISHPAGE_TITLE "Prime Broadcaster è installato"
!define MUI_FINISHPAGE_TEXT "Apri OBS: trovi il pannello in Strumenti → Prime Broadcaster e la fonte «Telefono (Prime Broadcaster)» tra le fonti.$\r$\n$\r$\nPer aggiornare in futuro basta riaprire il nuovo file di installazione."

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Italian"

Var ObsPlugins

; OBS deve essere chiuso, altrimenti il file del plugin è in uso e non si può sostituire.
!macro WAIT_OBS_CLOSED_FN PREFIX
Function ${PREFIX}WaitObsClosed
  retry:
  nsExec::ExecToStack '"$SYSDIR\cmd.exe" /c tasklist /FI "IMAGENAME eq obs64.exe" /NH | find /I "obs64.exe"'
  Pop $0
  Pop $1
  ${If} $0 == 0
    MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "OBS Studio è aperto.$\r$\n$\r$\nChiudilo e poi premi Riprova." IDRETRY retry
    Abort
  ${EndIf}
FunctionEnd
!macroend
!insertmacro WAIT_OBS_CLOSED_FN ""
!insertmacro WAIT_OBS_CLOSED_FN "un."

Function .onInit
  SetShellVarContext all
  StrCpy $ObsPlugins "$APPDATA\obs-studio\plugins"
FunctionEnd

Section "Plugin"
  Call WaitObsClosed

  ; Vecchie versioni (anche col nome di prova PrimeCast) e file della versione precedente
  RMDir /r "$ObsPlugins\primecast"
  RMDir /r "$ObsPlugins\prime-broadcaster\bin"
  RMDir /r "$ObsPlugins\prime-broadcaster\data"

  ; La cartella plugins viene creata se non esiste
  SetOutPath "$ObsPlugins\prime-broadcaster\bin\64bit"
  File "${PAYLOAD}\bin\64bit\prime-broadcaster.dll"
  SetOutPath "$ObsPlugins\prime-broadcaster\data"
  File /r "${PAYLOAD}\data\*.*"

  WriteUninstaller "$ObsPlugins\prime-broadcaster\disinstalla.exe"
  WriteRegStr HKLM "${UNINST_KEY}" "DisplayName" "Prime Broadcaster (plugin per OBS Studio)"
  WriteRegStr HKLM "${UNINST_KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "${UNINST_KEY}" "Publisher" "KappaGPrime"
  WriteRegStr HKLM "${UNINST_KEY}" "InstallLocation" "$ObsPlugins\prime-broadcaster"
  WriteRegStr HKLM "${UNINST_KEY}" "UninstallString" '"$ObsPlugins\prime-broadcaster\disinstalla.exe"'
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoModify" 1
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoRepair" 1
SectionEnd

Function un.onInit
  SetShellVarContext all
  StrCpy $ObsPlugins "$APPDATA\obs-studio\plugins"
FunctionEnd

Section "Uninstall"
  Call un.WaitObsClosed
  RMDir /r "$ObsPlugins\prime-broadcaster"
  DeleteRegKey HKLM "${UNINST_KEY}"
SectionEnd
