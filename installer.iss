[Setup]
AppName=Bridgebox
AppVersion=0.3
DefaultDirName={autopf}\Bridgebox
PrivilegesRequired=lowest
DisableDirPage=no
ShowLanguageDialog=yes
SetupIconFile=icon.ico
UninstallDisplayIcon={app}\icon.ico
OutputBaseFilename=Bridgebox-Setup
CloseApplications=force
[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"
Name: "de"; MessagesFile: "compiler:Languages\German.isl"
[Tasks]
Name: "desktop"; Description: "{cm:CreateDesktopIcon}"
[Files]
Source: "target\release\bridgebox.exe"; DestDir: "{app}"
Source: "icon.ico"; DestDir: "{app}"
[Icons]
Name: "{autoprograms}\Bridgebox"; Filename: "{app}\bridgebox.exe"; WorkingDir: "{app}"; IconFilename: "{app}\icon.ico"
Name: "{autodesktop}\Bridgebox"; Filename: "{app}\bridgebox.exe"; WorkingDir: "{app}"; IconFilename: "{app}\icon.ico"; Tasks: desktop
[Code]
function PrepareToInstall(var NeedsRestart: Boolean): String;
var r: Integer;
begin
  Exec('taskkill.exe', '/F /IM bridgebox.exe', '', SW_HIDE, ewWaitUntilTerminated, r);
  Result := '';
end;
[Run]
Filename: "{app}\bridgebox.exe"; WorkingDir: "{app}"; Flags: postinstall nowait
