; Instalador de FenixVPN para Windows (Inno Setup 6)
#ifndef AppVersion
  #define AppVersion "0.1.0"
#endif

[Setup]
AppId={{6E2B6F1C-8A55-4F0B-9C3E-FE1A0C2D7B11}
AppName=FenixVPN
AppVersion={#AppVersion}
AppPublisher=FenixVPN
AppPublisherURL=https://fenixvpn.rooteandroid1.eu.org
DefaultDirName={autopf}\FenixVPN
DefaultGroupName=FenixVPN
DisableProgramGroupPage=yes
OutputDir=..\dist
OutputBaseFilename=FenixVPN-Setup
SetupIconFile=fenix.ico
UninstallDisplayIcon={app}\FenixVPN.exe
Compression=lzma2/ultra64
SolidCompression=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
MinVersion=10.0
WizardStyle=modern
CloseApplications=yes
LicenseFile=..\..\LICENSE

[Languages]
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"

[Tasks]
Name: "desktopicon"; Description: "Crear acceso directo en el escritorio"; GroupDescription: "Accesos directos:"

[Files]
Source: "..\dist\FenixVPN.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\dist\wintun.dll"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\..\LICENSE"; DestDir: "{app}"; DestName: "LICENSE.txt"
Source: "..\dist\MicrosoftEdgeWebview2Setup.exe"; DestDir: "{tmp}"; Flags: deleteafterinstall; Check: NeedsWebView2

[Icons]
Name: "{autoprograms}\FenixVPN"; Filename: "{app}\FenixVPN.exe"
Name: "{autodesktop}\FenixVPN"; Filename: "{app}\FenixVPN.exe"; Tasks: desktopicon

[Run]
Filename: "{tmp}\MicrosoftEdgeWebview2Setup.exe"; Parameters: "/silent /install"; StatusMsg: "Instalando WebView2 de Microsoft..."; Check: NeedsWebView2; Flags: waituntilterminated
Filename: "{app}\FenixVPN.exe"; Description: "Abrir FenixVPN"; Flags: nowait postinstall skipifsilent shellexec

[UninstallDelete]
Type: filesandordirs; Name: "{userappdata}\FenixVPN\webview"

[Code]
function NeedsWebView2(): Boolean;
var v: String;
begin
  Result := not (
    RegQueryStringValue(HKLM, 'SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}', 'pv', v) and (v <> '') and (v <> '0.0.0.0')
  ) and not (
    RegQueryStringValue(HKCU, 'Software\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}', 'pv', v) and (v <> '') and (v <> '0.0.0.0')
  );
end;
