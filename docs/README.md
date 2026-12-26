# How SIGMA's documentation site is built

Maintainer notes, **not published** (METHODOLOGY §13.1, SIGMA D_0040). The developer guide
(`docs/src/developer.md`) is for someone using or extending SIGMA; this file is for whoever
changes how the site is produced. When the pipeline changes, update this file first: the two
have drifted before.

## Layout

| Path | What it is | Published |
|---|---|---|
| `docs/src/` | mdoc input: every page of the site, its `_config.yml`, `Gemfile` and assets | yes, through mdoc and Jekyll |
| `docs/helper/` | the `docs` project's only source root; it does not exist, as nothing is compiled there (CLI transcripts are pasted, not run: SIGMA CLAUDE.md §4) | no |
| `docs/structure.puml` | the diagram's source; `sbt puml` writes `docs/src/structure.svg` | the SVG only |
| `docs/ControlModules/` | `_TEMPLATE.md` and `_HOWTO.md`, the recipe for a new control-module type | no |
| `docs/examples/` | a scala-cli project (`scripting-demo.sc`) | no |
| `docs/README.md` | this file | no |


The published control-module specifications are `docs/src/control-modules/CM_*.md`; the
generators' FB templates cite them by that path in their header comment.

## The pipeline

```
docs/structure.puml ──puml──▶ docs/src/structure.svg
docs/src ──docs/mdoc──▶ target/mdoc ──jekyll──▶ target/site
library modules ──unidoc (‑siteroot target/mdoc)──▶ target/scala-*/unidoc ──injectApiStyles──▶ copied to target/site/api
```

`sbt site` is the first four steps — `puml; docs/mdoc; unidoc; injectApiStyles` — and is what
both a contributor and the Pages workflow run (one alias, METHODOLOGY §12.1). Jekyll and the
copy to `/api` need Ruby and run outside sbt.


**Locally**, from the repository root (PowerShell):

```powershell
.\scripts\sbt.ps1 -batch site
$env:BUNDLE_GEMFILE = "$PWD\docs\src\Gemfile"
bundle install
bundle exec jekyll build --source target/mdoc --destination target/site
$api = Get-ChildItem target -Directory -Filter 'scala-*' | ForEach-Object { Join-Path $_.FullName unidoc } | Where-Object { Test-Path $_ } | Select-Object -First 1
Copy-Item $api target/site/api -Recurse
```

Then `bundle exec jekyll serve --source target/mdoc --baseurl ''` to browse it. Without Ruby,
`sbt site` alone still executes every example and renders the API.

**On GitHub**, `.github/workflows/pages.yml` runs the same steps on `ubuntu-latest` with
Graphviz and Ruby 3.3, and deploys `target/site`. It is started by hand only, and does
nothing until *Settings ▸ Pages ▸ Source* is *GitHub Actions* — the maintainer's step (SIGMA D_0017).
Publishing on every push is its commented `push:` block; its `paths:` list must name every
module's `src/main` but the guards' and the examples', or that module's changes never reach the
site. `sbt checkPagesPaths` (in `checks`) holds it so, commented out or not (SIGMA D_0086).

## Why each step is shaped as it is

- **Jekyll renders `target/mdoc`, never `docs/src`.** kramdown rejects `scala mdoc:silent` as
  a fence language, and the input carries none of the results mdoc evaluated. That is why
  `_config.yml` and `Gemfile` sit in `docs/src`: mdoc copies them beside the pages.
- **`mdocOut` is the root's `target/mdoc`**, because unidoc's `-siteroot` and Jekyll's
  `--source` both read that exact path. mdoc runs with `--clean-target`: it only ever adds to
  its output, so a page moved or deleted in `docs/src` would otherwise stay on the site.
- **The `docs` project's source roots are redirected to `docs/helper`.** sbt's defaults sit
  inside `mdocIn`, and mdoc copies every non-markdown file there into the site.
- **`-siteroot` and `-project-logo` are set on root's `unidoc` only.** `Compile / doc` is what
  `packageDoc` publishes as each module's javadoc JAR, and must not carry the site. unidoc
  inherits the build's doc options (`-project`, `-project-version`) and adds only these two;
  repeating the inherited ones makes Scaladoc warn "Option -project was updated".
- **`unidocProjectFilter` drops `hmiCore.js`** (its sources are the JVM half's), the frontend,
  the reference projects, the CLI (an application), the generators' tests and the tooling.
- **`docs` depends on the library modules and the CLI**, so every page compiles against the API it describes.

- **Root's own `doc` renders nothing** — root has no sources. That once left `sbt site`
  green while producing no API at all (SIGMA §1.23). Every step therefore checks its own output:
  `injectApiStyles` fails on an API with no pages, and reads unidoc's `target` setting rather
  than a path, because a hand-kept list of API trees once fell three modules behind.
- **`puml` fails loudly.** PlantUML reports a syntax error as a warning ("no image in",
  "Error line") and exits 0, having written an error image; the task checks its log, the SVG
  text, and that the file was rewritten at all. It runs PlantUML on the JVM sbt runs on, not
  `java` from `PATH` (on Windows often Oracle's `java8path` stub), with `-charset UTF-8` — without
  it the em-dash in the title landed in the SVG as mojibake. It strips PlantUML's tracking
  metadata so a regenerated diagram diffs only where the model changed.
- **Graphviz comes from `GRAPHVIZ_DOT`.** Without it the task warns and falls back to
  smetana, which lays the diagram out but drops its links.
- **The API goes under `/api` with a `.nojekyll` marker.** Scaladoc's `_`-prefixed pages would
  otherwise be dropped by Pages' Jekyll. `upload-pages-artifact` v5 drops dotfiles unless
  `include-hidden-files: true`, which the workflow sets; v3 kept them (SIGMA D_0081). The workflow globs `target/scala-*/unidoc`: the
  directory is named for the Scala version.
- **Links to `/api` are absolute** (`aux_links` in `_config.yml`): it does not exist when mdoc
  runs, so a relative link to it cannot be checked and would warn.
- **The theme is a gem, not `remote_theme`.** A remote theme brings its files but not the gems
  behind its Liquid tags. Any gem that provides a tag goes in both `Gemfile` and `plugins:`.
- **The Open Graph image is set through `defaults:`.** jekyll-seo-tag silently ignores a
  root-level `image:`. Paths given to `logo:` and `image:` start with `/` and never repeat the
  `baseurl`. `_config.yml`'s `exclude:` carries a comment listing which assets are referenced,
  so nobody excludes one in use.
- **`description` in `_config.yml` equals the GitHub repository description.** Change both or
  neither.
- **`injectApiStyles` exists** because Scaladoc 3 copies `_assets/` from the siteroot but
  links no custom CSS.

- **Every page carries front matter, and `_config.yml` gives every page `layout: default`.**
  GitHub's own Pages build forgives both omissions through jekyll-optional-front-matter and
  jekyll-default-layout; the workflow's `jekyll build` forgives neither. Without front matter
  a page is copied as `.md`; without a layout it is rendered as a bare fragment, with no
  sidebar and no `<head>`, so no SEO or Open Graph tags. Both were measured on the first local
  build: 0 pages rendered, then 25 pages with no sidebar. The `nav_order` sequence is
  recorded in SIGMA CLAUDE.md §3.
- **Links are checked by `sbt checkDocLinks`** (part of `sbt checks`): every relative link and
  asset of `docs/src`, `_config.yml`'s `logo:` and `image:`, the diagram's `[[page.html]]`
  links and the README's, resolved against the filesystem with letter case compared. mdoc
  only warns on an unknown link and exits 0.

## The brand assets

`Banner.svg`, `logo_bw.svg` and `logo2.png` (METHODOLOGY §13.5) were derived from
`Logo_SIGMA.svg` once, by a scratch scala-cli script using Batik that was not committed
(SIGMA D_0040): it reads the emblem's four paths by id, writes the banner (the emblem beside the
expanded name) and the one-colour emblem, and renders the banner centred on a 1280 × 640
white card. They are ordinary files now: replace any of them by hand, keeping the name, the
banner's intrinsic `width`/`height`, and the PNG's 1280 × 640. Credits are in the README.
`Logo_SIGMA.svg` itself stays in `docs/src` as the source, and `_config.yml` excludes it from
the site: no page shows it (SIGMA D_0085).

## The vendored script

`docs/src/vendor/svg-pan-zoom/` is svg-pan-zoom 3.6.1 at a pinned commit, with its licence;
the commit and both SHA-256 hashes are in `NOTICE`. It lives outside `_assets/` because Jekyll
drops `_`-prefixed directories. To update it, download the new build at a tagged commit and
change `NOTICE` in the same commit; never load it from a CDN.
