# Workflow warisan Acode (dinonaktifkan)

GitHub hanya menjalankan berkas di `.github/workflows/`. Berkas di folder ini
sengaja dipindahkan ke sini karena milik proyek Acode asli (rilis nightly,
notifikasi komunitas, label PR, penutupan issue otomatis, dependabot) dan hanya
membuat notifikasi/email GitHub berisik pada fork pribadi ini.

Satu-satunya workflow aktif: `.github/workflows/ci.yml`.

Untuk mengaktifkan kembali satu berkas: pindahkan ke `.github/workflows/`
(untuk dependabot: ke `.github/dependabot.yml`, hapus akhiran `.disabled`).
`nightly-build.yml` adalah workflow yang dipanggil oleh `nightly-release.yml`
dan `on-demand-preview-releases-PR.yml`; pindahkan bersamaan bila dibutuhkan.
