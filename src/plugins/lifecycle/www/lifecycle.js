const SERVICE = "WebCodeLifecycle";

function call(action, args = []) {
	return new Promise((resolve, reject) => {
		cordova.exec(resolve, reject, SERVICE, action, args);
	});
}

module.exports = {
	/** Isi log siklus hidup (string, bagian terbaru). */
	getLog() {
		return call("getLog");
	},
	/** Tampilkan log dalam dialog native yang dapat disalin. */
	showLog() {
		return call("showLog");
	},
	/** Buat ulang Activity (memuat ulang tampilan) dan catat sebagai pemulihan manual. */
	recreate() {
		return call("recreate");
	},
	clearLog() {
		return call("clearLog");
	},
};
