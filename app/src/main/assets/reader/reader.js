import './foliate/view.js'

let view
let options = {}

const css = o => `
  html { color-scheme: ${o.theme === 'light' ? 'light' : 'dark'}; }
  html, body { background: ${o.background} !important; color: ${o.foreground} !important; }
  body { font-family: ${o.serif ? 'serif' : 'sans-serif'} !important; font-size: ${o.scale}% !important; }
  p, li, blockquote, dd { line-height: ${o.spacing} !important; -webkit-text-stroke: ${o.boldness / 100}px; }
  a:link { color: ${o.theme === 'light' ? '#1d4ed8' : '#93c5fd'}; }
`

window.applyOptions = o => {
  options = o
  document.body.style.background = o.background
  if (!view?.renderer) return
  view.renderer.setStyles?.(css(o))
  view.renderer.setAttribute('max-column-count', o.layout === 'single' ? '1' : '2')
}
window.next = () => view?.next()
window.prev = () => view?.prev()
window.goTo = target => view?.goTo(target)

async function open() {
  const params = new URLSearchParams(location.search)
  const name = params.get('name')
  const response = await fetch('/book/' + encodeURIComponent(name))
  if (!response.ok) throw new Error('Could not read the file')
  const file = new File([await response.blob()], name)
  view = document.createElement('foliate-view')
  document.body.append(view)
  view.addEventListener('relocate', e => AbsReader.relocated(e.detail.cfi ?? String(e.detail.section?.current ?? 0), e.detail.fraction ?? 0))
  view.addEventListener('load', e => {
    // Taps on the page edges turn pages.
    e.detail.doc.addEventListener('click', ev => {
      if (ev.target.closest('a')) return
      const x = ev.screenX / window.screen.width
      if (x < 0.25) view.goLeft()
      else if (x > 0.75) view.goRight()
      else AbsReader.tapped()
    })
  })
  await view.open(file)
  window.applyOptions(options)
  const toc = []
  const walk = (items, depth) => items?.forEach(i => { toc.push({ label: '  '.repeat(depth) + (i.label ?? '').trim(), href: i.href }); walk(i.subitems, depth + 1) })
  walk(view.book.toc, 0)
  AbsReader.contents(JSON.stringify(toc))
  const last = params.get('at')
  const fraction = Number(params.get('fraction') ?? 0)
  if (last?.startsWith('epubcfi')) await view.init({ lastLocation: last })
  else if (fraction > 0) await view.goToFraction(fraction)
  else await view.init({ showTextStart: true })
}

options = JSON.parse(AbsReader.options())
open().catch(e => AbsReader.failed(String(e?.message ?? e)))
