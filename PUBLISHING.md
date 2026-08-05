# Publishing

The Gradle side is done and verified — `./gradlew :lazycanvas:publishToMavenLocal`
produces a complete publication (AAR, sources jar, Dokka javadoc jar, POM, Gradle
module metadata). What's left is account and key setup, which only you can do.

## One-time setup

### 1. Sonatype Central Portal account

Register at <https://central.sonatype.com> and verify the `io.github.hagosalema`
namespace. Verification is automated for `io.github.*`: the portal asks you to
create a public GitHub repository with a specific name to prove you control the
account. No domain purchase needed — this is why the group ID is
`io.github.hagosalema` rather than a custom domain.

Then generate a **user token** (Account → Generate User Token). The token's
username and password — *not* your portal login — are what the build uses.

### 2. GPG signing key

Maven Central requires every artifact to be signed. **One key covers every artifact and
namespace** — if you already publish from this account, reuse the existing key rather than
generating another. A new key is only needed if the old one expired or was compromised.

```bash
gpg --full-generate-key      # RSA 4096, no expiry is fine; use a real email
gpg --list-secret-keys --keyid-format=long
```

Publish the public half so Central can verify signatures:

```bash
gpg --keyserver keyserver.ubuntu.com --send-keys <YOUR_KEY_ID>
```

Export the secret key in the in-memory format the build expects:

```bash
gpg --armor --export-secret-keys <YOUR_KEY_ID> | pbcopy
```

Keep the exported key out of the repo. `.gitignore` already blocks `*.gpg`,
`*.jks`, and `*.keystore`, but the safest place is your password manager.

### 3. GitHub secrets

In the repo: Settings → Secrets and variables → Actions.

| Secret | Value |
|---|---|
| `MAVEN_CENTRAL_USERNAME` | Portal user token username |
| `MAVEN_CENTRAL_PASSWORD` | Portal user token password |
| `SIGNING_IN_MEMORY_KEY` | Full armored secret key from step 2, newlines included |
| `SIGNING_IN_MEMORY_KEY_PASSWORD` | Passphrase for that key |

These names match the Gradle properties the publish plugin reads
(`signingInMemoryKey`), and the names already used on this account's other library, so
the same four values can be pasted straight across.

**Secrets are per-repository.** Having set them on another repo does not make them
visible here, and their values cannot be read back out of GitHub — so they have to be
entered again for this repository:

```bash
gh secret set MAVEN_CENTRAL_USERNAME --repo HagosAlema/LazyCanvas
gh secret set MAVEN_CENTRAL_PASSWORD --repo HagosAlema/LazyCanvas
gh secret set SIGNING_IN_MEMORY_KEY --repo HagosAlema/LazyCanvas < signing-key.asc
gh secret set SIGNING_IN_MEMORY_KEY_PASSWORD --repo HagosAlema/LazyCanvas
```

### 4. Local publishing (optional)

To publish from your machine instead of CI, put the same values in
`~/.gradle/gradle.properties` — never in the repo:

```properties
mavenCentralUsername=...
mavenCentralPassword=...
signingInMemoryKey=...
signingInMemoryKeyPassword=...
```

Signing is wired up only when `signingInMemoryKey` is present, so
`publishToMavenLocal` keeps working on a machine with no GPG setup at all.

## Releasing

1. Bump `VERSION_NAME` in `gradle.properties` to the release version (no
   `-SNAPSHOT`) and commit it.
2. Tag and push:

```bash
git tag v0.1.0 && git push origin v0.1.0
```

3. The `Publish` workflow verifies the tag matches `VERSION_NAME`, refuses
   SNAPSHOTs, runs the tests, and uploads.
4. Go to <https://central.sonatype.com/publishing/deployments> and **release the
   staged deployment manually.** This step is deliberately not automated: a
   published Maven Central version is immutable forever, so a bad tag should be
   discardable rather than permanent.
5. Bump `VERSION_NAME` to the next `-SNAPSHOT` and commit.

Artifacts appear on Maven Central within ~15 minutes of release, and in the
search index within a few hours.

## Verifying a release

```bash
./gradlew :lazycanvas:publishToMavenLocal
```

Then, in a scratch project, add `mavenLocal()` and depend on
`io.github.hagosalema:lazycanvas:<version>` to confirm the POM and metadata
resolve the way a real consumer would see them.
