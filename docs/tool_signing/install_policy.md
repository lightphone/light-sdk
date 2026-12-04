# Install policy

`LightInstallPolicy.decide` answers "can this APK be installed?". It is a pure function of:
- the source-stamp result
- the trust statement, if any
- the APK signing certificate reported by Android
- the manifest package name and `versionCode`
- the current trust bundle, if any
- the device filter level
- a lazy APK SHA-256 lookup, used only when approval requires it.

The stamp result must already be checked against the trust store's trusted stamp certificates.

## Filter levels

| Level                    | Installs and updates                               |
|--------------------------|----------------------------------------------------|
| `ExcludeAllApks`         | no third-party installs or updates                 |
| `AllowLightApprovedApks` | Light-signed APKs approved in the trust bundle     |
| `AllowLightSignedApks`   | any Light-signed APK                               |
| `AllowAllApks`           | anything, without checking                         |

To tell a user what a stricter level would have done with an APK, call `decide` again with that level.

## Decision flow

```mermaid
flowchart TD
    start([APK]) --> all{AllowAllApks?}
    all -- yes --> allow([Allow])
    all -- no --> purge{"Manifest package in purge list?"}
    purge -- yes --> remove([Purge])
    purge -- no --> stamp{"Stamp verified?"}
    stamp -- absent --> notLight([NotLightBuilt])
    stamp -- "failed / unavailable" --> bad([BadAttestation])
    stamp -- yes --> stmt{has statement?}
    stmt -- no --> notLight
    stmt -- yes --> signer{"Statement package and signer match APK?"}
    signer -- no --> notThis([StatementNotForThisApk])
    signer -- yes --> version{statement versionCode = manifest?}
    version -- no --> mismatch([VersionCodeMismatch])
    version -- yes --> level{level}
    level -- ExcludeAllApks --> filtered([FilteredOut])
    level -- AllowLightSignedApks --> allow
    level -- AllowLightApprovedApks --> approval{approved in bundle?}
    approval -- yes --> allow
    approval -- no --> denied(["NotApproved or SignerNotApprovedForTool"])
```

An APK is approved when the bundle has an `allow` entry for its package name with the same signing
certificate. The entry approves every Light-built build of the tool; there is no per-build list.
The entry's `minVersionCode` records the tool's first approved version and is not enforced yet.
To stop a tool's new installs and updates, remove its `allow` entry; to remove it everywhere, purge it.

## Outcomes

`Allow` installs the APK. `Deny` refuses it with one of these reasons:

| Reason                     | Meaning                                                        |
|----------------------------|----------------------------------------------------------------|
| `NotLightBuilt`            | no Light stamp, or no trust statement                          |
| `BadAttestation`           | the stamp does not verify, or could not be verified            |
| `StatementNotForThisApk`   | the statement names a different package or signing certificate |
| `VersionCodeMismatch`      | the statement and manifest disagree about `versionCode`        |
| `FilteredOut`              | the level admits no third-party APKs                           |
| `NotApproved`              | no approval for this tool                                      |
| `SignerNotApprovedForTool` | the tool is approved under a different signing certificate     |

`Purge(reason, bundleVersion)` refuses to install the package and tells runtime enforcement to
remove it if installed. The version identifies the accepted bundle that supplied the purge.
If multiple entries name the same package, the lexicographically smallest reason wins.

## Why purge comes first

Policy checks the manifest package before considering the stamp result. Changing or removing a
trust statement, using a different signing key, or changing the version cannot lift a purge.
`AllowAllApks`, the developer-signer exception and the Light-signer exception may override purge.
Purges only target community tools, which are never signed with Light's key. The emulator
development key may not override purge. An override still denies approval-protected APIs, such as
rideshare, unless the host grants them separately (LightOS does for Light-signed tools).

## Installed tools, updates, and protected access

An installed APK with a matching normal admission record can keep running if its build loses
approval or the filter becomes stricter, even at `ExcludeAllApks`, and keeps its SDK access. The record binds the package to
its exact APK hash, signer, version, and installation fingerprint. An exception alone does not earn
a normal admission record.

An update is evaluated against current install policy; it cannot reuse the installed version's
admission. Under `AllowLightApprovedApks`, the tool must therefore still have an `allow` entry in the
current bundle. Without a matching record, an installed APK also has to meet current policy before it can
earn admission.

When trust is unavailable, new installs and updates that require trust are refused. An unchanged,
valid APK with a matching normal admission keeps ordinary SDK access. It cannot use approval-protected
APIs until current approval can be checked again. An installed APK without matching admission can
lose SDK access, but a denial does not disable the Android package or uninstall it.

Retention does not override a purge or an invalid artifact. For a purge, the SDK closes access
and attempts resource cleanup before requesting uninstall. It does not change Android's enabled
setting or force-stop the package. Once queued, the uninstall goes through: switching to All Tools or
installing a developer-signed build afterwards doesn't cancel it.

`ToolEvaluation.trustContext` reports whether trust was unavailable, the store was available
without a bundle, or an accepted bundle was available. Only `FromBundle(version)` has a version.
A purge, including an overridden purge, always refers to the same bundle as its evaluation.

## APK hash

The install policy prefers build-ID matches and hashes at most once, only when checking an
approval by APK hash. Purge matching never uses the hash.
