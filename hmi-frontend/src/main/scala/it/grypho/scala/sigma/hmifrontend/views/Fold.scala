package it.grypho.scala.sigma.hmifrontend.views

import com.raquo.laminar.api.L.*
import it.grypho.scala.sigma.hmifrontend.AppState.*

/** Folding, in one place (M30.1, completed by M29.5).
  *
  * Not in [[Shared]] on purpose: that object documents itself as reading no
  * shared state, and everything here reads `AppState.foldVar`. Keeping the rule
  * intact is worth a second file.
  *
  * Bodies are always rendered and hidden with a class rather than swapped in and
  * out of the DOM. Two reasons, both practical: a section keeps its scroll
  * position and any half-typed input across a fold, and the same element
  * instances are never re-mounted, which is the failure mode when a `child <--`
  * rebuild hands Laminar elements it has already mounted once.
  *
  * **Defaults are content-dependent.** An empty section starts collapsed and a
  * populated one starts expanded, which is what makes folding reduce clutter on
  * open without ever hiding real content — the empty sections *are* the noise.
  * `foldVar` therefore records only what the user chose explicitly; everything
  * else is derived per render, so a section that later fills up opens by itself
  * rather than staying shut because it was empty once.
  */
private[hmifrontend] object Fold:

  /** Whether `key` is folded, given what its content implies. */
  def isFolded(key: String, defaultFolded: Boolean = false): Signal[Boolean] =
    foldVar.signal.map(_.getOrElse(key, defaultFolded))

  def toggle(key: String, defaultFolded: Boolean = false): Unit =
    foldVar.update { m => m.updated(key, !m.getOrElse(key, defaultFolded)) }

  /** The ▾ / ▸ affordance. Shared so every foldable thing folds the same way. */
  def marker(key: String, defaultFolded: Boolean = false): HtmlElement =
    span(
      cls := "fold-toggle",
      child.text <-- isFolded(key, defaultFolded).map(f => if f then "▸" else "▾"),
      onClick --> { _ => toggle(key, defaultFolded) }
    )

  /** Wraps a body so it can be hidden. */
  def body(key: String, extraClass: String, defaultFolded: Boolean)(
      content: Modifier[HtmlElement]*): HtmlElement =
    div(
      cls <-- isFolded(key, defaultFolded).map(f => if f then s"$extraClass folded" else extraClass),
      content
    )

  /** A titled, collapsible navigator region: PLANT / CLASSES / LIBRARY (P7).
    *
    * The whole header toggles, not only the marker — a 6px glyph is a poor click
    * target, and the header has no other action of its own.
    */
  def region(key: String, title: String, actions: HtmlElement*)(body: Modifier[HtmlElement]*): HtmlElement =
    div(
      // `nav:plant` also becomes the class `nav-plant`, so a region is addressable
      // for styling and for tests without relying on its position among siblings —
      // both `+` buttons in the panel are otherwise indistinguishable by selector.
      cls := s"nav-region ${key.replace(':', '-')}",
      div(
        cls := "nav-region-head",
        marker(key),
        span(cls := "nav-region-title", title, onClick --> { _ => toggle(key) }),
        actions
      ),
      Fold.body(key, "nav-region-body", defaultFolded = false)(body)
    )
