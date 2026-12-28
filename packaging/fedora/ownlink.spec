# The release binary is built and stripped by scripts/build-fedora.sh.
%global debug_package %{nil}

Name:           ownlink
Version:        %{ownlink_version}
Release:        1
Summary:        Android phone companion for the Fedora desktop
License:        MIT AND BSD-3-Clause AND Apache-2.0
URL:            https://github.com/AJAYMYTH/OwnLink
Source0:        %{url}/releases/download/v%{version}/OwnLink-%{version}-fedora-%{_arch}.tar.gz
Source1:        ownlink.desktop

ExclusiveArch:  x86_64 aarch64
BuildRequires:  desktop-file-utils
Requires:       gtk4 >= 4.10
Requires:       hicolor-icon-theme
Requires:       python3-gobject
Recommends:     pipewire
Recommends:     wireplumber

%description
OwnLink pairs Fedora with an Android phone. Its native GTK app mirrors phone
notifications, shares files, and controls Bluetooth calls.

%prep
%setup -q -n OwnLink-%{version}-fedora-%{_arch}

%install
install -Dpm 0755 ownlink %{buildroot}%{_libexecdir}/ownlink/ownlink
install -Dpm 0755 ownlink-desktop %{buildroot}%{_libexecdir}/ownlink/ownlink-desktop
sed -i '1c#!/usr/bin/python3' %{buildroot}%{_libexecdir}/ownlink/ownlink-desktop
install -dm 0755 %{buildroot}%{_bindir}
ln -sr %{buildroot}%{_libexecdir}/ownlink/ownlink-desktop %{buildroot}%{_bindir}/ownlink

desktop-file-install --dir=%{buildroot}%{_datadir}/applications %{SOURCE1}
install -Dpm 0644 ownlink-icons/hicolor/scalable/apps/ownlink.svg \
    %{buildroot}%{_datadir}/icons/hicolor/scalable/apps/ownlink.svg
install -dm 0755 %{buildroot}%{_libexecdir}/ownlink/ownlink-icons/hicolor/scalable/actions
install -pm 0644 ownlink-icons/hicolor/scalable/actions/*.svg \
    %{buildroot}%{_libexecdir}/ownlink/ownlink-icons/hicolor/scalable/actions/

%check
desktop-file-validate %{buildroot}%{_datadir}/applications/ownlink.desktop

%files
%license LICENSE THIRD_PARTY_NOTICES.txt ownlink-icons/NOTICE.txt
%doc README.md
%{_bindir}/ownlink
%{_libexecdir}/ownlink/
%{_datadir}/applications/ownlink.desktop
%{_datadir}/icons/hicolor/scalable/apps/ownlink.svg
