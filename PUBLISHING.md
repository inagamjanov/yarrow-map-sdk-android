# Publishing YarrowMapSDK as a Library

How to publish `uz.yarrow.map_sdk:android` to **GitHub Packages** so any app can install it with a
GitHub token. The repo is already wired up; publishing is a push.

## What gets published

| | |
|---|---|
| Artifact | `uz.yarrow.map_sdk:android:2.0.0` (AAR + sources jar + POM with dependencies) |
| From | the `:YarrowMapSDK` module (`maven-publish` + AGP `singleVariant("release")`) |
| To | `https://maven.pkg.github.com/inagamjanov/yarrow-map-sdk-android` |
| By | [`.github/workflows/ci.yml`](.github/workflows/ci.yml) on every push to `master`, using the workflow's built-in `GITHUB_TOKEN` (no secrets to configure) |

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

### 3. Watch it publish

Repo → **Actions** → the `CI` run builds everything and runs `publish`. When it's green, the
package appears under the repo's **Packages** section (right sidebar) as
`uz.yarrow.map_sdk.android`.

### 4. Verify from a consumer project

Follow the [README → Installation](README.md#installation): PAT with `read:packages`,
`gpr.user`/`gpr.key` in `~/.gradle/gradle.properties`, the maven block, and

```kotlin
implementation("uz.yarrow.map_sdk:android:2.0.0")
```

Gradle sync should resolve the AAR. That's the whole loop.

---

## Releasing a new version

1. Bump the version in **`YarrowMapSDK/build.gradle.kts`**:
   ```kotlin
   version = "2.1.0"
   ```
2. Update the version in the README / `docs/getting-started.md` install snippets.
3. Commit and push to `master`; CI publishes the new version automatically.
4. (Recommended) Tag it so releases are findable:
   ```bash
   git tag v2.1.0 && git push origin v2.1.0
   ```
   Optionally create a GitHub **Release** from the tag with changelog notes.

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

- Every consumer needs a PAT with **`read:packages`**, even if the repo is public (a GitHub
  Packages rule, not ours).
- For an organization: members inherit access from the repo; outside collaborators need repo read
  access. Fine-grained tokens work too if granted the repository + Packages read permission.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `401 Unauthorized` on publish | Token missing `write:packages`, or expired |
| `404` on publish | Repo doesn't exist, or the URL doesn't match the owner/name; fix `YarrowMapSDK/build.gradle.kts` |
| `409 Conflict` on publish | Version already published; bump `version` |
| Consumer `401` on sync | PAT missing `read:packages`, or `gpr.user`/`gpr.key` not in `~/.gradle/gradle.properties` |
| Consumer `Could not find uz.yarrow.map_sdk:android` | Maven block missing from `settings.gradle.kts`, or no published version matches the requested one |
| CI fails at `publish` only | Check the workflow kept `permissions: packages: write` |

## Security notes

- **Never commit an API key.** The sample app reads its Yarrow key from the git-ignored
  `local.properties` (`yarrow.accessToken=...`) via `BuildConfig`; the committed code contains only
  a placeholder, and the git history is verified clean.
- The CI token (`GITHUB_TOKEN`) is scoped to this repository and expires with each workflow run.
