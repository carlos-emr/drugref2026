# Release Process

DrugRef is released from the head of `main`, one annotated tag per version.
Two consumers depend on that:

- **CARLOS** (`carlos-emr/carlos`) builds the `carlos-emr-drugref` Debian
  package from the release named in its `debian/drugref.pin`: the tag and the
  exact commit it must resolve to.
- **carlos-podman** in its default `auto` mode deploys the WAR of the newest
  full (non-prerelease) release, falling back to the newest prerelease.

So a published release must be exactly what `main` held when it was tagged,
and a release candidate must never be published as a full release.

## Version contract

- The tag is the version: `MAJOR.MINOR.PATCH` (for example `1.0.0`) for a
  release, and `MAJOR.MINOR.PATCH-<suffix>` (for example `1.1.0-rc.1`) for a
  prerelease. There is no `v` prefix, matching the CARLOS and carlos-ctl tags.
- `pom.xml` `<version>` equals the tag at the tagged commit. The WAR's
  `META-INF/MANIFEST.MF` carries the same `Implementation-Version`, so an
  installed copy can be traced to its release.
- Tags are annotated and immutable: never move, delete or reuse one. A bad
  release is superseded by the next version.
- Between releases `main` carries the next `-SNAPSHOT` version, so a build of
  an untagged commit never claims to be a release.

`v1.0.0rc2` (March 2026) predates this contract; `1.0.0` is the first release
cut under it.

## Cutting a release

1. Merge a pull request that sets `pom.xml` `<version>` to the release version
   (for example `1.0.1-SNAPSHOT` to `1.0.1`).
2. Check that `main` is green and nothing else is about to merge.
3. Tag the head of `main` and push the tag:

   ```bash
   git fetch origin main
   git tag -a 1.0.1 -m "Release 1.0.1" origin/main
   git push origin 1.0.1
   ```

4. After the release is published, merge a pull request that sets the next
   snapshot version (for example `1.0.2-SNAPSHOT`).
5. Update CARLOS: set `tag=` and `ref=` in `debian/drugref.pin` and regenerate
   `debian/drugref-dependencies-lock.json` when the dependencies changed.

## What the release workflow checks and publishes

`.github/workflows/release.yml` runs when the tag is pushed. It refuses to
publish unless:

- the tag is `MAJOR.MINOR.PATCH` or `MAJOR.MINOR.PATCH-<suffix>`;
- the tag is annotated;
- the tag names the head of the default branch (a manual run, used to
  republish an existing tag, accepts any tag the default branch contains);
- `pom.xml` `<version>` equals the tag.

It then:

1. runs `mvn verify` against a disposable MariaDB service, as the test
   workflow does, so the MariaDB tests run too;
2. checks the WAR's `Implementation-Version` against the tag;
3. publishes `drugref2-<version>.war` and `drugref2-<version>.war.sha256`
   with a build-provenance attestation, after checking that the digests GitHub
   stored match what was built;
4. marks a suffixed tag as a prerelease, and any other tag as the latest
   release.

A run for a tag whose release is already published does nothing.

## Verifying a downloaded WAR

```bash
sha256sum -c drugref2-1.0.0.war.sha256
gh attestation verify drugref2-1.0.0.war --repo carlos-emr/drugref2026
```
