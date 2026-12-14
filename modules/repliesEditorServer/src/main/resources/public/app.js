import { createApi } from './api.js'
import { App } from './components.js'
import { createController } from './controller.js'
import { html, render } from './preact-htm.js'

render(html`<${App} ctrl=${createController(createApi())} />`, document.getElementById('app'))
