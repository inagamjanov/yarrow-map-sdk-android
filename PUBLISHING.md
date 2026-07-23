# Publishing YarrowMapSDK as a Library

How to publish `io.github.inagamjanov:yarrow-map-sdk`. Consumers install from **Maven Central**
(no token); CI also mirrors each tagged version to GitHub Packages. The repo is already wired up.

## What gets published

| | |
|---|---|
| Artifact | `io.github.inagamjanov:yarrow-map-sdk:2.0.0` (AAR + sources jar + javadoc jar + POM with dependencies) |
| From | the `:YarrowMapSDK` module (`com.vanniktech.maven.publish` plugin) |
| To | GitHub Packages (`maven.pkg.github.com/inagamjanov/yarrow-map-sdk-android`, via CI) and [Maven Central](#maven-central) (manual) |
| By | [`.github/workflows/ci.yml`](.github/workflows/ci.yml) on every `v*` tag push: Maven Central (signed in CI, released automatically) plus the GitHub Packages mirror. See [CI secrets](#ci-secrets-one-time-setup-for-automated-central-releases) |

---

## First-time publish

### 1. Create the GitHub repository

Create **`inagamjanov/yarrow-map-sdk-android`** (private is fine; GitHub Packages requires a token to
download either way). The name **must match the publish URL**; if you use a different owner/name,
update the URL in `YarrowMapSDK/build.gradle.kts` (and the README install snippet) first.

### 2. Push

```bash
git remote add origin https://github.com/inagamjanov/yarrow-map-sdk-android.git
```

```bash
git push -u origin master
```

### 3. Tag and watch it publish

CI publishes on version tags (after the [CI secrets](#ci-secrets-one-time-setup-for-automated-central-releases)
are configured):

```bash
git tag v2.0.0
```

```bash
git push origin v2.0.0
```

Repo → **Actions** → the `CI` run builds, releases the version to Maven Central, and mirrors it
to GitHub Packages (the repo's **Packages** section shows `io.github.inagamjanov.yarrow-map-sdk`).

### 4. Verify from a consumer project

Consumers install from Maven Central ([README → Installation](README.md#installation)), so the
real verification is after the [Maven Central release](#maven-central):

```kotlin
implementation("io.github.inagamjanov:yarrow-map-sdk:2.0.0")
```

Gradle sync should resolve the AAR with no extra repository. (GitHub Packages is a maintainer-side
mirror; checking it needs a PAT with `read:packages` and the `maven.pkg.github.com` repository
block, which consumer docs intentionally no longer show.)

---

## Releasing a new version

1. Bump the version in **`YarrowMapSDK/build.gradle.kts`**:
   ```kotlin
   version = "2.1.0"
   ```
2. Update the version in the README / `docs/getting-started.md` install snippets.
3. Commit and push to `master` (CI builds but does not publish).
4. Tag the release. **The tag push is the release**: CI signs, uploads, and releases the
   version to Maven Central, then mirrors it to GitHub Packages:
   ```bash
   git tag v2.1.0
   ```
   ```bash
   git push origin v2.1.0
   ```
   Optionally create a GitHub **Release** from the tag with changelog notes.

CI refuses to publish when the tag does not match the `version` in
`YarrowMapSDK/build.gradle.kts`, so a stray tag cannot release the wrong version.

### CI secrets (one-time setup for automated Central releases)

The Central publish step needs four repository secrets: repo **Settings -> Secrets and
variables -> Actions -> New repository secret**.

| Secret | Value |
|---|---|
| `MAVEN_CENTRAL_USERNAME` | Central portal user-token username |
| `MAVEN_CENTRAL_PASSWORD` | Central portal user-token password |
| `SIGNING_KEY` | The ASCII-armored GPG private key: whole output of the export below, including the `BEGIN`/`END` lines |
| `SIGNING_KEY_PASSWORD` | The GPG key's passphrase |

Export the armored key (then delete the file after pasting it into the secret):

```bash
gpg --export-secret-keys --armor YOUR_KEY_ID > signing-key.asc
```

### Releasing manually (fallback)

The local path still works when CI is unavailable, using the credentials in
`~/.gradle/gradle.properties`:

```bash
./gradlew publishToMavenCentral
```

then portal -> **Deployments -> Release** (or `publishAndReleaseToMavenCentral` in one step).

> GitHub Packages **rejects re-publishing an existing version** (`409 Conflict`). Every publish
> needs a version bump; there is no overwriting `2.0.0`.

## Publishing manually (without CI)

Requires a PAT with the **`write:packages`** scope:

```bash
GITHUB_USERNAME=your-username GITHUB_TOKEN=ghp_... ./gradlew publish
```

On Windows PowerShell:

```powershell
$env:GITHUB_USERNAME="your-username"; $env:GITHUB_TOKEN="ghp_..."; ./gradlew publish
```

## Access for consumers

Consumers use Maven Central: public, no token, nothing to grant. The GitHub Packages copy stays a
maintainer-side mirror; anyone who really needs it requires a PAT with `read:packages` plus repo
read access.

## Maven Central

Publishing to Maven Central is free and removes the token requirement for consumers: anyone can
install with plain `mavenCentral()`. The build is already wired (the `com.vanniktech.maven.publish`
plugin in `YarrowMapSDK/build.gradle.kts` handles the AAR, sources jar, javadoc jar, signing, and
the Central Portal upload). What remains is one-time account setup:

### 1. Create a Central Portal account

Sign up at [central.sonatype.com](https://central.sonatype.com) (signing in with GitHub is fine).

### 2. Namespace

Signing in with GitHub auto-verifies the **`io.github.inagamjanov`** namespace; that is the group
id the build publishes under, so nothing else is needed.

> Optional, later: to publish as `uz.yarrow.*` instead, register the `uz.yarrow` namespace in the
> portal and prove domain ownership with a DNS TXT record on `yarrow.uz`, then change
> `coordinates(...)` in `YarrowMapSDK/build.gradle.kts` and the install snippets.

### 3. Generate a portal token

Portal -> account menu -> **View Account -> Generate User Token**. Put the pair in
**`~/.gradle/gradle.properties`** (never in the repo):

```properties
mavenCentralUsername=TOKEN_USERNAME
mavenCentralPassword=TOKEN_PASSWORD
```

### 4. Create a GPG signing key (one-time)

Central requires signed artifacts. With [Gpg4win](https://gpg4win.org) or plain `gpg`:

```bash
gpg --full-generate-key
```

Pick RSA and RSA, 4096 bits, your real name and email, and a passphrase you'll remember. Then:

```bash
gpg --list-keys --keyid-format short
```

```bash
gpg --keyserver keyserver.ubuntu.com --send-keys YOUR_KEY_ID
```

```bash
gpg --export-secret-keys -o "%USERPROFILE%\.gnupg\secring.gpg"
```

And add to `~/.gradle/gradle.properties` (the key id is the 8-hex-char short id):

```properties
signing.keyId=YOUR_KEY_ID
signing.password=YOUR_PASSPHRASE
signing.secretKeyRingFile=C:/Users/YOU/.gnupg/secring.gpg
```

### 5. Publish

```bash
./gradlew publishToMavenCentral
```

This uploads and validates the bundle; release it from the portal's **Deployments** page. Or do
both in one step:

```bash
./gradlew publishAndReleaseToMavenCentral
```

Propagation to `mavenCentral()` takes up to a couple of hours (search indexing longer). Consumers
then need only:

```kotlin
implementation("io.github.inagamjanov:yarrow-map-sdk:2.0.0")
```

> Central releases are **permanent**: a published version can never be deleted or replaced, so
> double-check the version number before releasing. CI intentionally publishes only to GitHub
> Packages; Central releases stay a manual, deliberate step.

## Documentation website (GitHub Pages)

The site in `docs/index.html` is served by GitHub Pages. Enable it once: repo **Settings ->
Pages -> Source: Deploy from a branch -> Branch: `master`, folder: `/docs` -> Save**. The site
then lives at `https://inagamjanov.github.io/yarrow-map-sdk-android/` and redeploys on every push
that touches `docs/`.

> Pages on a free plan requires the repository to be **public**. The site, the guides, and the
> README all link to it.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 Unauthorized` on publish | Token missing `write:packages`, or expired |
| `404` on publish | Repo doesn't exist, or the URL doesn't match the owner/name; fix `YarrowMapSDK/build.gradle.kts` |
| `409 Conflict` on publish | Version already published; bump `version` |
| Consumer `Could not find io.github.inagamjanov:yarrow-map-sdk` | `mavenCentral()` missing from `settings.gradle.kts`, the Central release is not done (portal Deployments still pending), or propagation is still in progress (up to a couple of hours) |
| CI fails at `publish` only | Check the workflow kept `permissions: packages: write` |

## Security notes

- **Never commit an API key.** The sample app reads its Yarrow key from the git-ignored
  `local.properties` (`yarrow.accessToken=...`) via `BuildConfig`; the committed code contains only
  a placeholder, and the git history is verified clean.
- The CI token (`GITHUB_TOKEN`) is scoped to this repository and expires with each workflow run.
