import fsOperation from "fileSystem";
import { getDocText } from "cm/editorUtils";
import tutorial from "components/tutorial";
import alert from "dialogs/alert";
import dialog from "dialogs/dialog";
import markdownIt from "markdown-it";
import anchor from "markdown-it-anchor";
import MarkdownItGitHubAlerts from "markdown-it-github-alerts";
import mimeType from "mime-types";
import mustache from "mustache";
import openMarkdownPreview from "pages/markdownPreview";
import browser from "plugins/browser";
import helpers from "utils/helpers";
import Url from "utils/Url";
import $_console from "views/console.hbs";
import $_markdown from "views/markdown.hbs";
import config from "./config";
import EditorFile from "./editorFile";
import openFolder from "./openFolder";
import appSettings from "./settings";

/**@type {Server} */
let webServer;

// v0.7.2: hitung permintaan masuk vs terjawab supaya permintaan yang menggantung
// terlihat (palet perintah: "Laporan server preview").
const MAX_RECENT = 30;
const previewStats = {
	port: 0,
	startedAt: 0,
	incoming: 0,
	answered: 0,
	byStatus: {},
	pending: new Map(),
	recent: [],
};

function resetPreviewStats(port) {
	previewStats.port = port;
	previewStats.startedAt = Date.now();
	previewStats.incoming = 0;
	previewStats.answered = 0;
	previewStats.byStatus = {};
	previewStats.pending.clear();
	previewStats.recent.length = 0;
}

function trackRequest(req) {
	if (!req?.requestId) return;
	previewStats.incoming++;
	previewStats.pending.set(req.requestId, {
		path: req.path,
		method: req.method,
		at: Date.now(),
	});
}

function trackResponse(id, status) {
	const entry = previewStats.pending.get(id);
	previewStats.pending.delete(id);
	previewStats.answered++;
	previewStats.byStatus[status] = (previewStats.byStatus[status] || 0) + 1;
	previewStats.recent.push({
		path: entry?.path || "?",
		status,
		ms: entry ? Date.now() - entry.at : -1,
	});
	if (previewStats.recent.length > MAX_RECENT) previewStats.recent.shift();
}

/**
 * Ringkasan server preview untuk diagnosis (dapat disalin).
 * @returns {string}
 */
export function getPreviewReport() {
	const s = previewStats;
	if (!s.startedAt) return "Server preview belum pernah dijalankan.";
	const now = Date.now();
	const lines = [
		`Server preview port ${s.port}, berjalan ${Math.round((now - s.startedAt) / 1000)} detik`,
		`Permintaan masuk: ${s.incoming}, terjawab: ${s.answered}, belum terjawab: ${s.pending.size}`,
		`Status: ${
			Object.keys(s.byStatus)
				.map((code) => `${code} x${s.byStatus[code]}`)
				.join(", ") || "-"
		}`,
	];
	if (s.pending.size) {
		lines.push("", "Belum terjawab (umur, jalur):");
		for (const { path, at } of s.pending.values()) {
			lines.push(`  ${Math.round((now - at) / 1000)}s ${path}`);
		}
	}
	if (s.recent.length) {
		lines.push("", `${s.recent.length} jawaban terakhir (status, ms, jalur):`);
		for (const r of s.recent) lines.push(`  ${r.status} ${r.ms}ms ${r.path}`);
	}
	return lines.join("\n");
}

// An open console may outlive the server instance that created it.
const CONSOLE_THEME_STATE = "__acode_console_theme.json";

/**
 * Starts the server and run the active file in browser
 * @param {Boolean} isConsole
 * @param {"inapp"|"browser"} target
 * @param {Boolean} runFile
 */
async function run(
	isConsole = false,
	target = appSettings.value.previewMode,
	runFile = false,
) {
	/** @type {EditorFile} */
	const activeFile = isConsole ? null : editorManager.activeFile;

	if (!isConsole && Url.extname(activeFile?.filename || "") === ".md") {
		if (!(await activeFile?.canRun())) return;
		await openMarkdownPreview(activeFile);
		return;
	}

	if (!isConsole && !runFile) {
		const { serverPort, previewPort, previewMode, disableCache, host } =
			appSettings.value;
		if (serverPort !== previewPort) {
			const src = `http://${host}:${previewPort}`;
			if (previewMode === "browser") {
				system.openInBrowser(src);
				return;
			}

			browser.open(src);
			return;
		}
	}

	if (!isConsole && !(await activeFile?.canRun())) return;

	if (!isConsole && !localStorage.__init_runPreview) {
		localStorage.__init_runPreview = true;
		tutorial("run-preview", strings["preview info"]);
	}

	const uuid = helpers.uuid();

	let isLoading = false;
	let filename, pathName, extension;
	let port = appSettings.value.serverPort;
	let shouldExecuteScript = false;
	const MIMETYPE_HTML = mimeType.lookup("html");
	const CONSOLE_SCRIPT = uuid + "_console.js";
	const CONSOLE_WORKER_SCRIPT = uuid + "_console_worker.js";
	// Keep this route independent of the filename because characters such as
	// "#" and "?" change how browsers parse a URL.
	const EXECUTING_SCRIPT = uuid + "_script.js";
	const CONSOLE_THEME_STYLE = uuid + "_console_theme.css";
	const MARKDOWN_STYLE = uuid + "_md.css";
	const queue = [];

	if (activeFile) {
		filename = activeFile.filename;
		pathName = activeFile.location;
		extension = Url.extname(filename);

		if (!pathName && activeFile.uri) {
			pathName = Url.dirname(activeFile.uri);
		}
	}

	if (runFile && extension === "svg") {
		try {
			const fs = fsOperation(activeFile.uri);
			const res = await fs.readFile();
			const blob = new Blob([new Uint8Array(res)], {
				type: mimeType.lookup(extension),
			});

			dialog(filename, `<img src='${URL.createObjectURL(blob)}'>`);
		} catch (err) {
			helpers.error(err);
		}
		return;
	}

	if (!runFile && filename !== "index.html" && pathName) {
		const folder = openFolder.find(activeFile.uri);

		if (folder) {
			const { url } = folder;
			const fs = fsOperation(Url.join(url, "index.html"));

			try {
				if (await fs.exists()) {
					filename = "index.html";
					extension = "html";
					pathName = url;
					start();
					return;
				}

				next();
				return;
			} catch (err) {
				helpers.error(err);
				return;
			}
		}
	}

	next();

	function next() {
		if (extension === ".js" || isConsole) startConsole();
		else start();
	}

	function startConsole() {
		runConsole();
		start();
	}

	function runConsole() {
		if (!isConsole) shouldExecuteScript = true;
		isConsole = true;
		target = "inapp";
		filename = "console.html";
		pathName = `${ASSETS_DIRECTORY}www/`;
		port = config.CONSOLE_PORT;
	}

	function start() {
		if (target === "browser") {
			system.isPowerSaveMode((res) => {
				if (res) {
					alert(strings.info, strings["powersave mode warning"]);
				} else {
					startServer();
				}
			}, startServer);
		} else {
			startServer();
		}
	}

	function startServer() {
		if (webServer && previewStats.startedAt) {
			window.log?.("info", getPreviewReport());
		}
		webServer?.stop();
		resetPreviewStats(port);
		webServer = CreateServer(port, openBrowser, onError);
		webServer.setOnRequestHandler(handleRequest);

		function onError(err) {
			if (err === "Server already running") {
				openBrowser();
			} else {
				++port;
				start();
			}
		}
	}

	/**
	 * Requests handler
	 * @param {object} req
	 * @param {string} req.requestId
	 * @param {string} req.path
	 */
	// v0.7.1: setiap permintaan WAJIB dijawab. Error tidak lagi membiarkan
	// browser menunggu selamanya (aset lain ikut macet).
	function handleRequest(req) {
		trackRequest(req);
		try {
			handleRequestUnsafe(req);
		} catch (err) {
			fail(req?.requestId, req?.path, err);
		}
	}

	function handleRequestUnsafe(req) {
		const reqId = req.requestId;
		const guard = (promise) =>
			Promise.resolve(promise).catch((err) => fail(reqId, req.path, err));
		let reqPath = req.path.substring(1);

		if (!reqPath || reqPath.endsWith("/")) {
			reqPath += "index.html";
		}

		const ext = Url.extname(reqPath);
		let url = null;

		switch (reqPath) {
			case CONSOLE_SCRIPT:
				if (
					isConsole ||
					appSettings.value.console === appSettings.CONSOLE_LEGACY
				) {
					url = `${ASSETS_DIRECTORY}/build/console.js`;
				} else {
					url = `${DATA_STORAGE}/eruda.js`;
				}
				guard(sendFileContent(url, reqId, "application/javascript"));
				break;

			case CONSOLE_WORKER_SCRIPT:
				url = `${ASSETS_DIRECTORY}/build/consoleWorker.js`;
				guard(sendFileContent(url, reqId, "application/javascript"));
				break;

			case CONSOLE_THEME_STYLE:
				sendText(getConsoleThemeSnapshot().css, reqId, "text/css");
				break;

			case CONSOLE_THEME_STATE:
				sendText(
					JSON.stringify(getConsoleThemeSnapshot()),
					reqId,
					"application/json",
				);
				break;

			case EXECUTING_SCRIPT: {
				const text = getDocText(activeFile?.session?.doc);
				sendText(text, reqId, "application/javascript");
				break;
			}

			case MARKDOWN_STYLE:
				url = appSettings.value.markdownStyle;
				if (url) guard(sendFileContent(url, reqId, "text/css"));
				else sendText("img {max-width: 100%;}", reqId, "text/css");
				break;

			default:
				guard(sendByExt());
				break;
		}

		async function sendByExt() {
			if (isConsole) {
				if (reqPath === "console.html") {
					sendText(
						mustache.render($_console, {
							CONSOLE_SCRIPT,
							CONSOLE_WORKER_SCRIPT,
							CONSOLE_THEME_STYLE,
							CONSOLE_THEME_STATE,
							EXECUTING_SCRIPT: shouldExecuteScript ? EXECUTING_SCRIPT : null,
							APP_THEME_TYPE: getConsoleThemeSnapshot().type,
						}),
						reqId,
						MIMETYPE_HTML,
					);
					return;
				}

				if (reqPath === "favicon.ico") {
					sendIco(ASSETS_DIRECTORY, reqId);
					return;
				}
			}

			if (activeFile.SAFMode === "single") {
				if (filename === reqPath) {
					sendText(
						getDocText(activeFile.session?.doc),
						reqId,
						mimeType.lookup(filename),
					);
				} else {
					error(reqId);
				}
				return;
			}

			let url = activeFile.uri;
			let file = activeFile.SAFMode === "single" ? activeFile : null;

			if (pathName) {
				url = Url.join(pathName, reqPath);
				file = editorManager.getFile(url, "uri");
			} else if (!activeFile.uri && filename === reqPath) {
				file = activeFile;
			}

			if (!url && !file) {
				error(reqId);
				return;
			}

			// Handle extensionless URLs (e.g., "about" -> "about.html" or "about/index.html")
			if (!ext && pathName) {
				// Try exact match first for extensionless files (LICENSE, README, etc.)
				const exactUrl = Url.join(pathName, reqPath);
				const exactFs = fsOperation(exactUrl);
				if (await exactFs.exists()) {
					sendFile(exactUrl, reqId);
					return;
				}

				// Try path.html
				const htmlUrl = Url.join(pathName, reqPath + ".html");
				const htmlFile = editorManager.getFile(htmlUrl, "uri");
				if (htmlFile?.loaded && htmlFile.isUnsaved) {
					sendHTML(getDocText(htmlFile.session?.doc), reqId);
					return;
				}
				const htmlFs = fsOperation(htmlUrl);
				if (await htmlFs.exists()) {
					sendFileContent(htmlUrl, reqId, MIMETYPE_HTML);
					return;
				}

				// Try path/index.html
				const indexUrl = Url.join(pathName, reqPath, "index.html");
				const indexFs = fsOperation(indexUrl);
				if (await indexFs.exists()) {
					sendFileContent(indexUrl, reqId, MIMETYPE_HTML);
					return;
				}

				error(reqId);
				return;
			}

			switch (ext) {
				case ".htm":
				case ".html":
					if (!url || (file && file.loaded && file.isUnsaved)) {
						sendHTML(getDocText(file.session?.doc), reqId);
					} else {
						sendFileContent(url, reqId, MIMETYPE_HTML);
					}
					break;

				case ".md":
					if (file) {
						const html = markdownIt({ html: true })
							.use(MarkdownItGitHubAlerts)
							.use(anchor, {
								slugify: (s) =>
									s
										.trim()
										.toLowerCase()
										.replace(/[^a-z0-9]+/g, "-"),
							})
							.render(getDocText(file.session?.doc));
						const doc = mustache.render($_markdown, {
							html,
							filename,
							MARKDOWN_STYLE,
						});
						sendText(doc, reqId, MIMETYPE_HTML);
					}
					break;

				default:
					if (!url || (file && file.loaded && file.isUnsaved)) {
						sendText(
							getDocText(file.session?.doc),
							reqId,
							mimeType.lookup(file.filename),
						);
					} else if (url) {
						if (reqPath === "favicon.ico") {
							sendIco(ASSETS_DIRECTORY, reqId);
						} else if (await fsOperation(url).exists()) {
							sendFile(url, reqId);
						} else {
							// 404 jujur (mis. /.well-known/... yang diminta Chrome), bukan 500.
							error(reqId);
						}
					} else {
						error(reqId);
					}
					break;
			}
		}
	}

	function getConsoleThemeSnapshot() {
		return {
			css: document.head.querySelector("style#app-theme")?.textContent || "",
			type: document.body.getAttribute("theme-type") || "dark",
		};
	}

	/**
	 * Satu-satunya jalan keluar jawaban: menghitung lalu meneruskan ke server.
	 * @param {string} id
	 * @param {object} data
	 */
	function respond(id, data) {
		trackResponse(id, data?.status ?? 200);
		webServer?.send(id, data);
	}

	/**
	 * Sends 404 error
	 * @param {string} id
	 */
	function error(id) {
		respond(id, {
			status: 404,
			body: "File not found!",
		});
	}

	/**
	 * Menjawab 500 berisi alasan dan mencatatnya, supaya kegagalan membaca satu
	 * berkas tidak membuat browser menunggu tanpa akhir.
	 */
	function fail(id, subject, err) {
		const reason = err?.message || String(err);
		window.log?.("error", `Preview: gagal melayani ${subject}: ${reason}`);
		if (!id) return;
		respond(id, {
			status: 500,
			body: `WebCode IDE: gagal melayani ${subject}: ${reason}`,
			headers: { "Content-Type": "text/plain; charset=utf-8" },
		});
	}

	/**
	 * Sends favicon
	 * @param {string} assets
	 * @param {string} reqId
	 */
	function sendIco(assets, reqId) {
		const ico = Url.join(assets, "res/logo/favicon.ico");
		sendFile(ico, reqId);
	}

	/**
	 * Sends HTML file
	 * @param {string} text
	 * @param {string} id
	 */
	function sendHTML(text, id) {
		const js = `<!-- Injected code, this is not present in original code --><meta name="viewport" content="width=device-width, initial-scale=1.0, interactive-widget=resizes-content" />
    <script class="${uuid}">window.__consoleWorkerScript = "/${CONSOLE_WORKER_SCRIPT}";</script>
    <script class="${uuid}" src="/${CONSOLE_SCRIPT}" crossorigin="anonymous"></script>
    <script class="${uuid}">
      if(window.eruda){
        eruda.init({
          theme: 'dark'
        });

        ${
					target === "inapp"
						? "eruda._shadowRoot.querySelector('.eruda-entry-btn').style.display = 'none';"
						: ""
				}

        sessionStorage.setItem('__console_available', true);
        document.addEventListener('showconsole', function () {eruda.show()});
        document.addEventListener('hideconsole', function () {eruda.hide()});
      }else if(document.querySelector('c-toggler')){
        ${
					target === "inapp" ||
					(target !== "inapp" && !appSettings.value.showConsoleToggler)
						? "document.querySelector('c-toggler').style.display = 'none';"
						: ""
				}
      }
      setTimeout(function(){
        var scripts = document.querySelectorAll('.${uuid}');
        scripts.forEach(function(el){document.head.removeChild(el)});
      }, 0);
    </script><!-- Injected code, this is not present in original code -->`;
		text = text.replace(/><\/script>/g, ' crossorigin="anonymous"></script>');
		const part = text.split("<head>");
		if (part.length === 2) {
			text = `${part[0]}<head>${js}${part[1]}`;
		} else if (/<html>/i.test(text)) {
			text = text.replace("<html>", `<html><head>${js}</head>`);
		} else {
			text = `<head>${js}</head>` + text;
		}
		sendText(text, id);
	}

	/**
	 * Sends file
	 * @param {string} path
	 * @param {string} id
	 * @returns
	 */
	async function sendFile(path, id) {
		if (isLoading) {
			queue.push(() => sendFile(path, id));
			return;
		}

		isLoading = true;
		const subject = path;
		try {
			const protocol = Url.getProtocol(path);
			const ext = Url.extname(path);
			const mimetype = mimeType.lookup(ext) || "application/octet-stream";
			if (/s?ftp:/.test(protocol)) {
				const cacheFile = Url.join(
					CACHE_STORAGE,
					protocol.slice(0, -1) + path.hashCode(),
				);
				await fsOperation(path).readFile(); // membaca berkas jauh membuat cache
				path = cacheFile;
			} else if (protocol === "content:") {
				try {
					path = await new Promise((resolve, reject) => {
						sdcard.formatUri(path, resolve, reject);
					});
				} catch (_formatError) {
					// Cadangan: salin lewat pembaca berkas bila formatUri gagal.
					path = await copyToCache(path);
				}
			} else if (!/^file:/.test(protocol)) {
				path = await copyToCache(path);
			}

			respond(id, {
				status: 200,
				path,
				headers: {
					"Content-Type": mimetype,
				},
			});
		} catch (err) {
			fail(id, subject, err);
		} finally {
			// Selalu dilepas, walau error: dulu satu error membuat semua
			// permintaan berikutnya antre selamanya.
			isLoading = false;
			const next = queue.shift(); // FIFO (dulu LIFO: permintaan lama kelaparan)
			if (typeof next === "function") next();
		}
	}

	async function copyToCache(path) {
		const fileContent = await fsOperation(path).readFile();
		const tempFileName = path.hashCode();
		const tempFile = Url.join(CACHE_STORAGE, tempFileName);
		if (!(await fsOperation(tempFile).exists())) {
			await fsOperation(CACHE_STORAGE).createFile(tempFileName, fileContent);
		} else {
			await fsOperation(tempFile).writeFile(fileContent);
		}
		return tempFile;
	}

	/**
	 * Sends file content
	 * @param {string} url
	 * @param {string} id
	 * @param {string} mime
	 * @param {(txt: string) => string} processText
	 * @returns
	 */
	async function sendFileContent(url, id, mime, processText) {
		const fs = fsOperation(url);

		if (!(await fs.exists())) {
			error(id);
			return;
		}

		let text = await fs.readFile(appSettings.value.defaultFileEncoding);
		text = processText ? processText(text) : text;
		if (mime === MIMETYPE_HTML) {
			sendHTML(text, id);
		} else {
			sendText(text, id, mime);
		}
	}

	/**
	 * Sends text
	 * @param {string} text
	 * @param {string} id
	 * @param {string} mimeType
	 * @param {(txt: string) => string} processText
	 */
	function sendText(text, id, mimeType, processText) {
		respond(id, {
			status: 200,
			body: processText ? processText(text) : text,
			headers: {
				"Content-Type": mimeType || "text/html",
			},
		});
	}

	/**
	 * Opens the preview in browser
	 */
	function openBrowser() {
		console.count("openBrowser");
		const src = `http://localhost:${port}/${filename}`;
		if (target === "browser") {
			system.openInBrowser(src);
			return;
		}

		browser.open(src, isConsole);
	}
}

export default run;
