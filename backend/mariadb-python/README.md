# Mission No Caste — FastAPI + MySQL / MariaDB API

This Python **FastAPI + PyMySQL** backend works with both **MySQL 8+** and **MariaDB 10.11+** (`utf8mb4`), including Windows 11 **XAMPP / phpMyAdmin** locally and managed cloud MySQL in production.

## 1. Verify Database Schema in phpMyAdmin
Ensure the `mission_no_caste` database exists with the three tables (`posts`, `comments`, `users`). If starting fresh, import `schema.sql` via phpMyAdmin's **Import** tab.

## 2. Configure Environment Variables (`.env`)
`app.py` always loads `.env` from `backend/mariadb-python/.env` using an absolute path (independent of your current PowerShell folder). OS environment variables override `.env` in production.

- **Local XAMPP development** (`.env`, gitignored):
  ```env
  APP_ENV=development
  DB_HOST=127.0.0.1
  DB_PORT=3306
  DB_NAME=mission_no_caste
  DB_USER=root
  DB_PASS=
  DB_SSL=false
  API_ADMIN_TOKEN=replace-with-a-strong-32-char-random-token
  ```
- Supports `DB_PASS`, `DB_PASSWORD`, `MYSQL_*`, or `DATABASE_URL` / `MYSQL_URL`.
- **Production security:** Never use `root` or an empty password in production. Set `APP_ENV=production` and configure a dedicated least-privilege MySQL user (see the bottom of `schema.sql`) via host environment variables.

## 3. Run on Windows 11 (PowerShell)
Make sure **MySQL** is started in the XAMPP Control Panel, then run:

```powershell
cd backend\mariadb-python
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
uvicorn app:app --host 127.0.0.1 --port 8000
```

## 4. Verify Endpoints Locally
- **Health check:** `http://127.0.0.1:8000/health` → returns `{"status":"ok","database":"connected","databaseName":"mission_no_caste"}`
- **Interactive API docs:** `http://127.0.0.1:8000/docs` (enabled when `APP_ENV=development`; disabled automatically when `APP_ENV=production`)
- **Public endpoints:** `GET /posts`, `PATCH /posts/{id}/likes`, `PATCH /posts/{id}/comments-count`, `GET /posts/{id}/comments`, `POST /posts/{id}/comments`, `POST /users`
- **Admin endpoints** *(require `Authorization: Bearer <API_ADMIN_TOKEN>`)*: `POST /posts`, `DELETE /posts/{id}`, `DELETE /posts/{id}/comments/{commentId}`, `GET /users`, `GET /users/{phoneNumber}`, `GET /imagekit-auth`

## 5. Connect the Android App
Expose the API over **HTTPS** (e.g. `cloudflared tunnel --url http://127.0.0.1:8000` for local testing, or deploy to a cloud host with HTTPS), then open the **Secrets panel in AI Studio** and set:
- `MARIADB_API_BASE_URL` = `https://<your-url>` (no trailing slash)
- `MARIADB_API_KEY` = your exact `API_ADMIN_TOKEN`
 