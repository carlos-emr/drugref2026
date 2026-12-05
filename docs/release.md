# Release Process

DrugRef is released from the head of `main`, one annotated tag per version.
Two consumers depend on that:

- **CARLOS** (`carlos-emr/carlos`) builds the `carlos-emr-drugref` Debian
  package from the release named in its `debian/drugref.pin`: the tag and the
  exact commit it must resolve to.
- **carlos-podman** in its default `auto` mode deploys the WAR of the newest
  full (non-prerelease) release by publish time, falling back to the newest
  prerelease.

So a published release must be exactly what `main` held when it was tagged,
a release candidate must never be published as a full release, and a full
release must never be published after a newer one.

## Version contract

- The tag is the version: `MAJOR.MINOR.PATCH` (for example `1.0.0`) for a
  release, and `MAJOR.MINOR.PATCH-<suffix>` (for example `1.1.0-rc.1`) for a
  prerelease. There is no `v` prefix, matching the CARLOS and carlos-ctl tags.
- `pom.xml` `<version>` equals the tag at the tagged commit. The WAR's
  `META-INF/MANIFEST.MF` carries the same `Implementation-Version`, so an
  installed copy can be traced to its release.
- Tags are annotated and immutable: never move, delete or reuse one. A bad
  release is superseded by the next version.
- A full release is newer than every full release already published.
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
- the tag still names the commit the run started for;
- for a new release, the tag names the default branch head observed by the runner;
- `pom.xml` `<version>` equals the tag;
- for a full release, no newer full release is already published.

It then:

1. runs `mvn verify` against a disposable MariaDB service, as the test
   workflow does, so the MariaDB tests run too;
2. checks the WAR's `Implementation-Version` against the tag;
3. publishes `drugref2-<version>.war` and `drugref2-<version>.war.sha256`
   with a build-provenance attestation, after checking that the release holds
   exactly those two files, by name, with the digests just built;
4. marks a suffixed tag as a prerelease, and a newer full version as the latest
   release. The workflow compares full releases numerically by major, minor, and
   patch version. It queues release runs so another tag cannot publish between
   the version check and publication.

A run for a published tag verifies the existing WAR's attestation against the
tag's commit. A match ends the run without uploading or publishing anything.

## Retrying a release

There is no manual trigger. If a run fails after its checks pass (a flaky
test or a network error), use **Re-run jobs** on that run. The re-run repeats
every check, then builds and publishes, reusing any draft release the first
attempt created.

An unpublished tag must still name the head of `main` when the run validates
it. GitHub's tag-push event identifies the tagged commit and the default
branch's name, so the workflow checks the branch head fetched by the runner.
If `main` advances before validation, cut the next version from the new head.

A re-run uses the workflow file of the tagged commit, so it repeats a fault in
the workflow itself. The publish step for 1.0.0 failed that way, on its last
check, after it had uploaded the assets and matched them against the build. In
that case the draft already holds the built and attested files.

Publish such a draft by hand only while the workflow's own rules still hold.
The tag must still name `<commit>`, the commit the failed run built, which
appears as that run's head commit. A full release must also still be newer than
every published full release: consumers such as carlos-podman deploy the newest
by publish time. If either has changed, leave the draft unpublished and release
the next version.

Otherwise, set `tag` and `commit` at the top of the block below, run it in
bash, and then re-run the failed run. The block publishes the draft as the
workflow would have, and stops at the first check that fails, before anything
is published:

- the draft must hold exactly the WAR and its checksum, the WAR must match the
  checksum, and its attestation must name `<commit>` and the release workflow;
- just before publishing, the tag must still name `<commit>` and no release
  run may be queued or in progress, since one could publish between these
  checks and the edit (a run that starts later must build and test before it
  can publish);
- for a full release, no newer full release may be published. A prerelease
  never displaces a full release, so it is published as a prerelease that is
  not marked latest.

Until the block finishes, push no release tag, re-run no release run and
publish nothing else by hand: its checks cannot hold those back. With the
release published, the re-run verifies the WAR's attestation against the
tag's commit and ends without building.

```bash
(
  set -euo pipefail
  tag='<tag>' commit='<commit>' repo=carlos-emr/drugref2026
  war="drugref2-$tag.war" dir="$(mktemp -d)"
  trap 'rm -rf -- "$dir"' EXIT
  gh release download "$tag" --repo "$repo" --dir "$dir"
  test "$(ls -A "$dir" | sort | paste -sd ' ' -)" = "$war $war.sha256"
  (cd "$dir" && sha256sum -c "$war.sha256")
  gh attestation verify "$dir/$war" --repo "$repo" \
    --signer-workflow "$repo/.github/workflows/release.yml" \
    --source-ref "refs/tags/$tag" --source-digest "$commit"
  test "$(git ls-remote "https://github.com/$repo.git" "refs/tags/$tag^{}" | cut -f1)" = "$commit"
  active="$(gh api --paginate "repos/$repo/actions/workflows/release.yml/runs?per_page=100" \
    --jq '.workflow_runs[] | select(.status != "completed") | .status')"
  test -z "$active"
  case "$tag" in
    *-*) gh release edit "$tag" --repo "$repo" --draft=false --prerelease --latest=false ;;
    *)
      newest="$(gh api --paginate "repos/$repo/releases?per_page=100" \
        --jq '.[] | select(.draft == false and .prerelease == false) | .tag_name' \
        | { grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' || true; } | sort -V | tail -n 1)"
      test -z "$newest" || test "$(printf '%s\n%s\n' "$newest" "$tag" | sort -V | tail -n 1)" = "$tag"
      gh release edit "$tag" --repo "$repo" --draft=false --prerelease=false --latest ;;
  esac
)
```

## Protecting the release tags

The workflow refuses a tag that moves while it runs, but only the repository
can stop a published tag from moving later. Under **Settings → Rules →
Rulesets**, add a tag ruleset targeting `[0-9]*` that restricts updates and
deletions, with no bypass. To limit who can cut a release, add a second tag
ruleset for `[0-9]*` that restricts creations, and list the release managers
as its bypass actors.

## Verifying a downloaded WAR

```bash
sha256sum -c drugref2-1.0.0.war.sha256
gh attestation verify drugref2-1.0.0.war --repo carlos-emr/drugref2026
```
