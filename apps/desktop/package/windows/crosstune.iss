; Packs target\release\crosstune.exe as an installer, for one person and with no administrator, with Inno Setup:
;   iscc /DVersion=0.1.0 /DTarget=C:\path\to\target package\windows\crosstune.iss
#ifndef Target
  #define Target "..\..\target"
#endif

[Setup]
; What Windows knows the app by. A new one would install it twice.
AppId={{729AAF2D-B2EB-4F47-B2BF-175B05CE06A8}
AppName=Crosstune
AppVersion={#Version}
AppVerName=Crosstune
AppPublisher=astrovm
AppPublisherURL=https://crosstune.cc
AppSupportURL=https://github.com/astrovm/crosstune/issues
DefaultDirName={autopf}\Crosstune
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
CloseApplications=yes
SetupIconFile=..\..\icons\icon.ico
UninstallDisplayIcon={app}\crosstune.exe
WizardStyle=modern dynamic
Compression=lzma2/max
SolidCompression=yes
OutputDir={#Target}\package
OutputBaseFilename=Crosstune-{#Version}-setup

[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "de"; MessagesFile: "compiler:Languages\German.isl"
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"
Name: "it"; MessagesFile: "compiler:Languages\Italian.isl"
Name: "ja"; MessagesFile: "compiler:Languages\Japanese.isl"
Name: "ko"; MessagesFile: "compiler:Languages\Korean.isl"
Name: "nl"; MessagesFile: "compiler:Languages\Dutch.isl"
Name: "pl"; MessagesFile: "compiler:Languages\Polish.isl"
Name: "pt"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"
Name: "ru"; MessagesFile: "compiler:Languages\Russian.isl"
Name: "tr"; MessagesFile: "compiler:Languages\Turkish.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; Flags: unchecked

[Files]
Source: "{#Target}\release\crosstune.exe"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\Crosstune"; Filename: "{app}\crosstune.exe"; AppUserModelID: "cc.crosstune.Crosstune"
Name: "{autodesktop}\Crosstune"; Filename: "{app}\crosstune.exe"; AppUserModelID: "cc.crosstune.Crosstune"; Tasks: desktopicon

[Registry]
Root: HKA; Subkey: "Software\Classes\crosstune"; ValueType: string; ValueData: "URL:Crosstune"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\crosstune"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKA; Subkey: "Software\Classes\crosstune\DefaultIcon"; ValueType: string; ValueData: "{app}\crosstune.exe,0"
Root: HKA; Subkey: "Software\Classes\crosstune\shell\open\command"; ValueType: string; ValueData: """{app}\crosstune.exe"" ""%1"""

[Run]
Filename: "{app}\crosstune.exe"; Description: "{cm:LaunchProgram,Crosstune}"; Flags: nowait postinstall skipifsilent
