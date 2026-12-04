---
name: fork-pull-request
description: Open a pull request for the current feature branch in the personal fork geryruslandi/komikku, always against geryruslandi/komikku master. Uses the repository's existing pull request template, but fills the summary with generic business-level changes only, with no commit hashes, file paths, class names or other implementation details. Checks the branch, verifies the build, writes the title and body, pushes the branch and opens the PR. Use when asked to create or open a PR in the personal fork geryruslandi/komikku, rather than in komikku-app/komikku.
argument-hint: "[draft]"
---

# Open a pull request in geryruslandi/komikku

Input: nothing, or `draft` to open the PR as a draft.

This skill stops when the PR is open. It does not handle review comments or CI after creation.

## Fixed target

- **Repository:** `geryruslandi/komikku` only. Pass `-R geryruslandi/komikku` to every `gh` command, so the repository is never inferred from the current directory or from another remote.
- **Base:** `master` only. Always pass `--base master`, even when the branch was created from another branch.
- **Head:** the current feature branch, pushed to `origin`, which must point at `geryruslandi/komikku`.

Never create a PR in `komikku-app/komikku` or any upstream repository, and never create one in `geryruslandi/komikku` against any base other than `master`. If asked for another repository or base, stop and say this skill is limited to `geryruslandi/komikku` `master`.

AGENTS.md "Mandatory rules for AI agents" applies to everything committed and pushed: the branch is a feature branch, never `master` or `main`, with the build and formatting checks below passing.

## 1. Preflight

1. `git branch --show-current` prints a feature branch name: not `master` / `main` and not an empty detached HEAD. Otherwise stop and ask, since a PR cannot go from `master` to `master`.
2. `git fetch origin`, so `origin/master` and the remote-tracking branch are current.
3. `git status --short` is empty. If not, stop and ask whether the changes belong in the PR and must be committed first, or stay out of it. Never commit or discard them on your own.
4. `git log --oneline origin/master..HEAD` is not empty. If it is, the branch has nothing to contribute to `master`; stop and say so.
5. No PR already covers this branch:

   ```bash
   gh pr list -R geryruslandi/komikku --head <branch> --base master --state all --json number,title,url,state
   ```

   When one is `OPEN`, don't create a duplicate: report its URL and stop, or, only when the user asks, update it with `gh pr edit <number> -R geryruslandi/komikku --title '<title>' --body-file <file>` using the title and body from step 3. When a PR for the branch is `MERGED` or `CLOSED`, ask whether to open a new one.
6. `git remote get-url origin` contains `geryruslandi/komikku`. If it doesn't, stop and ask: the branch must be pushed to the fork, not to another remote.
7. The fork is reachable: `gh repo view geryruslandi/komikku --json nameWithOwner --jq .nameWithOwner` prints `geryruslandi/komikku`. If it fails, stop and report the authentication or access error.

## 2. Verify

AGENTS.md "Formatting & build verification", in this order:

```bash
./gradlew spotlessApply
./gradlew spotlessCheck
./gradlew assembleDebug
```

Use `./gradlew :app:compileDebugKotlin` instead of `assembleDebug` only when the user asks for a quick compile check. Then run the unit tests of each touched module that has them.

`spotlessApply` may rewrite files. If it does, ask before committing the formatting, then rerun the checks; never open the PR with uncommitted changes.

If a check fails, stop. Fix only what is needed, commit the fix after asking, and rerun the checks; never open a PR on a failing build. Report what ran and passed, and what was not run.

## 3. Write the title and description

### Title

A short, user-facing summary of what the PR changes, following the fork's existing titles: `feat(<area>): ...`, `fix(<area>): ...`, `docs(<area>): ...`, or the same without an area. The part after the prefix names the user-visible change, not the implementation. No commit list and no "various fixes".

### Description

1. Read the template from the base branch, not from the feature branch: `git show origin/master:.github/pull_request_template.md`.
2. Read what the branch does: `git log --format='%h %s%n%b' origin/master..HEAD`, `git diff --stat origin/master...HEAD`, and the diff itself where a commit title doesn't say what a user sees.
3. Build the body from the template:
   - replace the template's HTML instruction comment with a `## Summary` section;
   - keep the template's `---` separator, reaction footer and link definitions exactly as they are;
   - include the template's `### Images` table only when the changes are visual, and replace the sample Octocat rows with the user's screenshots (or remove the section when there are none);
   - add `Closes #<N>` only when the branch closes an issue in `geryruslandi/komikku`; otherwise add no issue line;
   - keep the body to the summary, the optional issue line, the optional images, the separator and the footer. Do not add a "What changed", "Notes for review" or verification section.
4. The summary lists **generic business changes only**:
   - one bullet per user-visible outcome, not per commit, file or module;
   - start with what the user gets: Add, Fix, Improve, Keep, Remove, Support, Speed up;
   - name the app area in plain language (library, reader, downloads, extensions, search, backup, settings, vault);
   - merge commits that serve one outcome into one bullet;
   - leave out work with no user-visible effect: refactors, cleanups, formatting, dependency bumps, tests, CI and build tooling;
   - if the whole branch is internal, write one line saying there are no user-visible changes instead of inventing business changes;
   - never include commit hashes or subjects, file paths, class/function/module names, dependency or library names, database tables or migration numbers, preference keys, build tasks or test names, or upstream PR/issue numbers.
5. Before opening, reread the summary as someone who has never seen the code. If a bullet needs code knowledge to understand, rewrite it in user terms or drop it.
6. One line per paragraph or bullet; no manual line wrapping.
7. Write the body to a scratchpad file and pass it with `--body-file`; never inline it in the shell.

Example body for a feature branch:

```markdown
## Summary

- Add a private vault that keeps extension settings, downloads and notifications separate from the standard library.
- Fix animated AVIF pages and stale page loads in the reader.

---

Add a :+1: [reaction] to [pull requests you find important].

[reaction]: https://github.blog/2016-03-10-add-reactions-to-pull-requests-issues-and-comments/
[pull requests you find important]: https://github.com/komikku-app/komikku/pulls?q=is%3Aopen+sort%3Areactions-%2B1-desc
```

## 4. Push and open

1. Confirm the branch once more (`git branch --show-current`) and push it: `git push -u origin <branch>`.
2. Create the PR against the fork's `master`:

   ```bash
   gh pr create -R geryruslandi/komikku --base master --head <branch> \
     --title '<title>' --body-file <file>
   ```

   Add `--draft` when the input says `draft`.
3. Verify the result:

   ```bash
   gh pr view <url> -R geryruslandi/komikku --json url,baseRefName,headRefName,state,title
   ```

   The URL must start with `https://github.com/geryruslandi/komikku/pull/`, and the PR must report `baseRefName: master`, the expected head branch and `state: OPEN`.
4. Report the URL, title, base and head, the list of business changes, and what was verified.
