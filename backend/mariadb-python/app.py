"""
Mission No Caste — FastAPI + MySQL / MariaDB REST API
Works with MySQL 8+ and MariaDB 10.11+ (manageable via phpMyAdmin).
Provides independent storage for images, posters, and videos with thumbnails and HTTP Range requests.
"""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import logging
import os
import queue
import re
import secrets
import ssl
import threading
import time
import uuid
from contextlib import asynccontextmanager, contextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Iterator
from urllib.parse import unquote, urlparse

import pymysql
from dotenv import load_dotenv
from fastapi import Depends, FastAPI, File, Header, HTTPException, Query, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from sse_starlette.sse import EventSourceResponse
from pydantic import BaseModel, Field
from pymysql.cursors import DictCursor

# Always load .env from this backend directory regardless of current working directory.
BASE_DIR = Path(__file__).resolve().parent
ENV_PATH = BASE_DIR / ".env"
load_dotenv(dotenv_path=ENV_PATH, override=False)

logger = logging.getLogger("mission_no_caste_api")
logging.basicConfig(level=logging.INFO)

MAX_BODY_BYTES = 262_144  # 256 KB for JSON payloads
MAX_COUNTER_VALUE = 10_000_000
LOCAL_DB_HOSTS = frozenset({"127.0.0.1", "localhost", "::1"})

# --- INDEPENDENT MEDIA STORAGE FOLDERS ---
UPLOAD_BASE_DIR = BASE_DIR / "uploads"
IMAGES_DIR = UPLOAD_BASE_DIR / "images"
IMAGES_THUMB_DIR = IMAGES_DIR / "thumbnails"

POSTERS_DIR = UPLOAD_BASE_DIR / "posters"
POSTERS_THUMB_DIR = POSTERS_DIR / "thumbnails"

VIDEOS_DIR = UPLOAD_BASE_DIR / "videos"
VIDEOS_THUMB_DIR = VIDEOS_DIR / "thumbnails"

for d in [IMAGES_THUMB_DIR, POSTERS_THUMB_DIR, VIDEOS_THUMB_DIR]:
    d.mkdir(parents=True, exist_ok=True)


def _is_truthy(value: str | None) -> bool:
    return (value or "").strip().lower() in ("1", "true", "yes", "on")


def _app_env() -> str:
    return (os.getenv("APP_ENV") or "development").strip().lower()


def _docs_enabled() -> bool:
    explicit = os.getenv("ENABLE_DOCS")
    if explicit is not None and explicit.strip() != "":
        return _is_truthy(explicit)
    return _app_env() != "production"


class DatabaseConfigError(Exception):
    def __init__(self, message: str, database_name: str = "") -> None:
        super().__init__(message)
        self.message = message
        self.database_name = database_name


class DatabaseConnectionError(Exception):
    def __init__(self, message: str, reason: str, database_name: str = "") -> None:
        super().__init__(message)
        self.message = message
        self.reason = reason
        self.database_name = database_name


@dataclass(frozen=True)
class MySqlConfig:
    host: str
    port: int
    user: str
    password: str
    database: str
    use_ssl: bool
    pool_size: int

    def pool_signature(self) -> tuple[str, int, str, str, bool, int]:
        return (self.host, self.port, self.user, self.database, self.use_ssl, self.pool_size)


class MySqlConnectionPool:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._signature: tuple[str, int, str, str, bool, int] | None = None
        self._pool: queue.LifoQueue[pymysql.connections.Connection] = queue.LifoQueue(maxsize=5)

    def _ensure_pool(self, config: MySqlConfig) -> queue.LifoQueue[pymysql.connections.Connection]:
        sig = config.pool_signature()
        with self._lock:
            if self._signature != sig:
                self._drain_locked()
                self._pool = queue.LifoQueue(maxsize=config.pool_size)
                self._signature = sig
            return self._pool

    def _drain_locked(self) -> None:
        while True:
            try:
                conn = self._pool.get_nowait()
            except queue.Empty:
                break
            self._safe_close(conn)

    @staticmethod
    def _safe_close(conn: pymysql.connections.Connection) -> None:
        try:
            conn.close()
        except Exception:
            pass

    @staticmethod
    def _connect(config: MySqlConfig) -> pymysql.connections.Connection:
        params: dict[str, Any] = {
            "host": config.host,
            "port": config.port,
            "user": config.user,
            "password": config.password,
            "database": config.database,
            "charset": "utf8mb4",
            "cursorclass": DictCursor,
            "autocommit": False,
            "connect_timeout": 10,
            "read_timeout": 15,
            "write_timeout": 15,
        }
        if config.use_ssl:
            params["ssl"] = ssl.create_default_context()
        return pymysql.connect(**params)

    def acquire(self, config: MySqlConfig) -> pymysql.connections.Connection:
        pool = self._ensure_pool(config)
        while True:
            try:
                conn = pool.get_nowait()
            except queue.Empty:
                break
            try:
                conn.ping(reconnect=True)
                return conn
            except Exception:
                self._safe_close(conn)
        return self._connect(config)

    def release(
        self,
        config: MySqlConfig,
        conn: pymysql.connections.Connection,
        *,
        broken: bool = False,
    ) -> None:
        if broken or not getattr(conn, "open", False):
            self._safe_close(conn)
            return
        try:
            conn.rollback()
        except Exception:
            self._safe_close(conn)
            return

        pool = self._ensure_pool(config)
        try:
            pool.put_nowait(conn)
        except queue.Full:
            self._safe_close(conn)

    def close_all(self) -> None:
        with self._lock:
            self._drain_locked()
            self._signature = None


_connection_pool = MySqlConnectionPool()


def ensure_media_metadata_table(conn: pymysql.connections.Connection) -> None:
    try:
        with conn.cursor() as cur:
            cur.execute("""
            CREATE TABLE IF NOT EXISTS `media_metadata` (
              `id` VARCHAR(64) NOT NULL,
              `media_type` ENUM('image', 'poster', 'video') NOT NULL,
              `filename` VARCHAR(255) NOT NULL,
              `storage_path` VARCHAR(512) NOT NULL,
              `media_url` VARCHAR(1024) NOT NULL,
              `thumbnail_url` VARCHAR(1024) NOT NULL DEFAULT '',
              `mime_type` VARCHAR(128) NOT NULL DEFAULT '',
              `file_size` BIGINT NOT NULL DEFAULT 0,
              `created_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              PRIMARY KEY (`id`),
              UNIQUE KEY `uk_media_type_filename` (`media_type`, `filename`),
              KEY `idx_media_created` (`media_type`, `created_at` DESC)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
            """)
        conn.commit()
    except Exception as e:
        logger.warning("Auto table setup warning: %s", e)


@asynccontextmanager
async def lifespan(_app: FastAPI):
    try:
        with db_connection() as conn:
            ensure_media_metadata_table(conn)
    except Exception as e:
        logger.warning("Database init warning: %s", e)
    yield
    _connection_pool.close_all()


_enable_docs = _docs_enabled()
app = FastAPI(
    title="Mission No Caste MySQL API",
    docs_url="/docs" if _enable_docs else None,
    redoc_url="/redoc" if _enable_docs else None,
    openapi_url="/openapi.json" if _enable_docs else None,
    lifespan=lifespan,
)

_allowed_origin = os.getenv("ALLOWED_ORIGIN", "").strip()
if _allowed_origin and _allowed_origin != "*":
    app.add_middleware(
        CORSMiddleware,
        allow_origins=[_allowed_origin],
        allow_methods=["GET", "POST", "PATCH", "DELETE", "OPTIONS"],
        allow_headers=["Content-Type", "Authorization"],
    )


class PostCreateRequest(BaseModel):
    id: str | None = None
    type: str = "POST"
    authorName: str = ""
    authorTitle: str = ""
    authorAvatar: str = ""
    clientTimestamp: int | None = None
    title: str = ""
    content: str = ""
    imageUrl: str = ""
    videoDuration: str = ""
    videoTagline: str = ""
    videoUrl: str = ""
    category: str = "General"
    likesCount: int = Field(default=0, ge=0, le=MAX_COUNTER_VALUE)
    commentsCount: int = Field(default=0, ge=0, le=MAX_COUNTER_VALUE)
    sharesCount: int = Field(default=0, ge=0, le=MAX_COUNTER_VALUE)


class LikesUpdateRequest(BaseModel):
    likesCount: int = Field(default=0, ge=0, le=MAX_COUNTER_VALUE)


class CommentsCountUpdateRequest(BaseModel):
    commentsCount: int = Field(default=0, ge=0, le=MAX_COUNTER_VALUE)


class CommentCreateRequest(BaseModel):
    authorName: str = "Community"
    commentText: str = ""
    clientTimestamp: int | None = None
    parentRemoteId: str = ""
    replyToAuthorName: str = ""


class UserContactRequest(BaseModel):
    name: str = ""
    phoneNumber: str = ""


class AdminLoginPayload(BaseModel):
    username: str
    password: str


@app.middleware("http")
async def security_and_body_limit_middleware(request: Request, call_next):
    # Allow larger body limit for media upload endpoints (up to 100 MB)
    is_upload_route = request.url.path in (
        "/api/images/upload",
        "/api/posters/upload",
        "/api/videos/upload",
    )
    max_limit = 104_857_600 if is_upload_route else MAX_BODY_BYTES

    content_length = request.headers.get("content-length")
    if content_length is not None:
        try:
            if int(content_length) > max_limit:
                return JSONResponse(
                    status_code=413,
                    content={"error": "Request payload too large."},
                )
        except ValueError:
            return JSONResponse(
                status_code=400,
                content={"error": "Invalid Content-Length header."},
            )

    response = await call_next(request)
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["Cache-Control"] = "no-store"
    return response


@app.exception_handler(DatabaseConfigError)
async def database_config_error_handler(_request: Request, exc: DatabaseConfigError):
    return JSONResponse(status_code=503, content={"error": exc.message})


@app.exception_handler(DatabaseConnectionError)
async def database_connection_error_handler(_request: Request, exc: DatabaseConnectionError):
    return JSONResponse(status_code=503, content={"error": exc.message})


@app.exception_handler(HTTPException)
async def http_exception_handler(_request: Request, exc: HTTPException):
    detail = exc.detail if isinstance(exc.detail, str) else "Request failed."
    return JSONResponse(status_code=exc.status_code, content={"error": detail})


@app.exception_handler(Exception)
async def unhandled_exception_handler(_request: Request, exc: Exception):
    logger.exception("Unhandled API error: %s", type(exc).__name__)
    return JSONResponse(status_code=500, content={"error": "Internal server error."})


def is_placeholder_value(value: str) -> bool:
    trimmed = (value or "").strip()
    if not trimmed:
        return True
    return trimmed.endswith("_PLACEHOLDER") or trimmed.endswith("_DEFAULT_VALUE") or trimmed.startswith("CHANGE_ME")


def is_configured_secret(value: str) -> bool:
    return not is_placeholder_value(value)


def _first_present_env(*keys: str) -> tuple[str, str]:
    for key in keys:
        val = os.getenv(key)
        if val is not None and val.strip() != "":
            return key, val.strip()
    return "", ""


def _resolve_mysql_config() -> MySqlConfig:
    db_name = (os.getenv("DB_NAME") or os.getenv("MYSQL_DATABASE") or "").strip()
    if is_placeholder_value(db_name):
        raise DatabaseConfigError("DB_NAME is not configured.", database_name=db_name)

    db_user = (os.getenv("DB_USER") or os.getenv("MYSQL_USER") or "").strip()
    if is_placeholder_value(db_user):
        raise DatabaseConfigError("DB_USER is not configured.", database_name=db_name)

    pass_key, pass_val = _first_present_env("DB_PASS", "DB_PASSWORD", "MYSQL_PASSWORD")
    if not pass_key:
        host_val = (os.getenv("DB_HOST") or os.getenv("MYSQL_HOST") or "127.0.0.1").strip().lower()
        if host_val not in LOCAL_DB_HOSTS or _app_env() == "production":
            raise DatabaseConfigError("DB_PASS is not set.", database_name=db_name)
        db_pass = ""
    else:
        if is_placeholder_value(pass_val):
            raise DatabaseConfigError("DB_PASS contains a placeholder value.", database_name=db_name)
        db_pass = pass_val

    db_host = (os.getenv("DB_HOST") or os.getenv("MYSQL_HOST") or "127.0.0.1").strip()
    port_raw = os.getenv("DB_PORT") or os.getenv("MYSQL_PORT") or "3306"
    try:
        db_port = int(port_raw.strip())
    except ValueError:
        raise DatabaseConfigError("DB_PORT must be an integer.", database_name=db_name)

    use_ssl = _is_truthy(os.getenv("DB_SSL"))
    try:
        pool_size = max(1, min(20, int(os.getenv("DB_POOL_SIZE", "5").strip())))
    except ValueError:
        pool_size = 5

    return MySqlConfig(
        host=db_host,
        port=db_port,
        user=db_user,
        password=db_pass,
        database=db_name,
        use_ssl=use_ssl,
        pool_size=pool_size,
    )


def _translate_mysql_error(exc: pymysql.MySQLError, config: MySqlConfig) -> DatabaseConnectionError:
    err_num = exc.args[0] if exc.args else 0
    err_msg = str(exc.args[1]) if len(exc.args) > 1 else str(exc)

    if err_num == 1045:
        return DatabaseConnectionError(
            f"MySQL authentication failed for user '{config.user}' on database '{config.database}' (errno {err_num}).",
            reason="access_denied",
            database_name=config.database,
        )
    if err_num == 1049:
        return DatabaseConnectionError(
            f"MySQL database '{config.database}' does not exist (errno {err_num}).",
            reason="database_not_found",
            database_name=config.database,
        )
    if err_num in (2002, 2003, 2005, 2013):
        return DatabaseConnectionError(
            f"Unable to connect to MySQL server at {config.host}:{config.port} (errno {err_num}).",
            reason="server_unreachable",
            database_name=config.database,
        )
    return DatabaseConnectionError(
        f"MySQL error (errno {err_num}): {err_msg}",
        reason="mysql_error",
        database_name=config.database,
    )


@contextmanager
def db_connection() -> Iterator[pymysql.connections.Connection]:
    config = _resolve_mysql_config()
    try:
        conn = _connection_pool.acquire(config)
    except pymysql.MySQLError as exc:
        raise _translate_mysql_error(exc, config) from exc

    broken = False
    try:
        yield conn
    except pymysql.MySQLError as exc:
        broken = True
        logger.warning("Database error during request execution: %s", exc)
        raise _translate_mysql_error(exc, config) from exc
    except Exception:
        broken = True
        raise
    finally:
        _connection_pool.release(config, conn, broken=broken)


_FAILED_LOGIN_ATTEMPTS: dict[str, tuple[int, float]] = {}


class ChangePasswordPayload(BaseModel):
    username: str = "vervenest"
    currentPassword: str
    newPassword: str


def check_login_rate_limit(key: str) -> None:
    now = time.time()
    record = _FAILED_LOGIN_ATTEMPTS.get(key)
    if record:
        count, lockout_until = record
        if now < lockout_until:
            remaining_secs = int(lockout_until - now)
            raise HTTPException(
                status_code=429,
                detail=f"Too many failed login attempts. Account locked for {remaining_secs} seconds.",
            )
        elif now >= lockout_until and count >= 5:
            _FAILED_LOGIN_ATTEMPTS.pop(key, None)


def record_failed_login(key: str) -> None:
    now = time.time()
    count, _ = _FAILED_LOGIN_ATTEMPTS.get(key, (0, 0.0))
    count += 1
    lockout_until = now + (900.0 if count >= 5 else 0.0)
    _FAILED_LOGIN_ATTEMPTS[key] = (count, lockout_until)


def reset_failed_login(key: str) -> None:
    _FAILED_LOGIN_ATTEMPTS.pop(key, None)


def hash_password(password: str, salt: bytes | None = None) -> str:
    if salt is None:
        salt = secrets.token_bytes(16)
    derived = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, 100000)
    return f"pbkdf2:sha256:100000${salt.hex()}${derived.hex()}"


def verify_password(plain_password: str, stored_password: str) -> bool:
    if not stored_password:
        return False
    if stored_password.startswith("pbkdf2:sha256:"):
        try:
            parts = stored_password.split("$")
            if len(parts) == 3:
                iterations = int(parts[0].split(":")[2])
                salt = bytes.fromhex(parts[1])
                expected_hash = bytes.fromhex(parts[2])
                derived = hashlib.pbkdf2_hmac("sha256", plain_password.encode("utf-8"), salt, iterations)
                return hmac.compare_digest(derived, expected_hash)
        except Exception:
            return False
    # Backward compatibility for existing plaintext passwords before migration:
    return hmac.compare_digest(plain_password.strip(), stored_password.strip())


def require_admin_auth(authorization: str | None = Header(default=None)) -> None:
    if not authorization:
        raise HTTPException(
            status_code=401,
            detail="Authorization header required.",
        )

    parts = authorization.strip().split()
    if len(parts) != 2 or parts[0].lower() != "bearer":
        raise HTTPException(
            status_code=401,
            detail="Invalid Authorization header format. Expected Bearer <token>.",
        )

    token = parts[1].strip()
    if not token:
        raise HTTPException(status_code=401, detail="Empty admin token.")

    env_expected = os.getenv("API_ADMIN_TOKEN", "").strip()
    if is_configured_secret(env_expected) and secrets.compare_digest(token, env_expected):
        return

    try:
        with db_connection() as conn:
            with conn.cursor() as cur:
                cur.execute("SELECT username FROM admins WHERE api_token = %s", (token,))
                if cur.fetchone():
                    return
    except Exception as e:
        logger.warning("Database token verification check failed: %s", e)

    raise HTTPException(status_code=401, detail="Invalid or expired admin session token.")


def now_millis() -> int:
    return int(time.time() * 1000)


def trim_max(val: str | None, max_len: int) -> str:
    return (val or "").strip()[:max_len]


def safe_int(val: Any, default: int = 0, min_val: int = 0, max_val: int = MAX_COUNTER_VALUE) -> int:
    try:
        num = int(val)
        return max(min_val, min(max_val, num))
    except (TypeError, ValueError):
        return default


def map_post_row(row: dict[str, Any]) -> dict[str, Any]:
    return {
        "id": str(row["id"]),
        "type": str(row["type"]),
        "authorName": str(row["author_name"]),
        "authorTitle": str(row["author_title"]),
        "authorAvatar": str(row["author_avatar"]),
        "clientTimestamp": safe_int(row["client_timestamp"], 0, 0),
        "title": str(row["title"]),
        "content": str(row["content"]),
        "imageUrl": str(row["image_url"]),
        "videoDuration": str(row["video_duration"]),
        "videoTagline": str(row["video_tagline"]),
        "videoUrl": str(row["video_url"]),
        "category": str(row["category"]),
        "likesCount": safe_int(row["likes_count"], 0, 0, MAX_COUNTER_VALUE),
        "commentsCount": safe_int(row["comments_count"], 0, 0, MAX_COUNTER_VALUE),
        "sharesCount": safe_int(row["shares_count"], 0, 0, MAX_COUNTER_VALUE),
        "createdAtMillis": safe_int(row["created_at_millis"], 0, 0),
    }


def map_comment_row(row: dict[str, Any]) -> dict[str, Any]:
    return {
        "id": str(row["id"]),
        "postRemoteId": str(row["post_id"]),
        "authorName": str(row["author_name"]),
        "commentText": str(row["comment_text"]),
        "clientTimestamp": safe_int(row["client_timestamp"], 0, 0),
        "likesCount": safe_int(row["likes_count"], 0, 0, MAX_COUNTER_VALUE),
        "parentRemoteId": str(row.get("parent_remote_id") or ""),
        "replyToAuthorName": str(row.get("reply_to_author_name") or ""),
        "createdAtMillis": safe_int(row["created_at_millis"], 0, 0),
    }


def map_user_row(row: dict[str, Any]) -> dict[str, Any]:
    return {
        "phoneNumber": str(row["phone_number"]),
        "name": str(row["name"]),
        "createdAtMillis": safe_int(row["created_at_millis"], 0, 0),
    }


# --- MEDIA UTILITIES & STREAMING ---
def generate_image_thumb(src_path: Path, dest_thumb_path: Path):
    try:
        from PIL import Image
        with Image.open(src_path) as img:
            img.load()
            rgb_img = img.convert("RGB")
            rgb_img.thumbnail((320, 320))
            rgb_img.save(dest_thumb_path, "JPEG", quality=85)
            rgb_img.close()
    except Exception as e:
        logger.warning("Failed to generate image thumbnail for %s: %s", src_path, e)


def generate_video_thumb(src_path: Path, dest_thumb_path: Path):
    try:
        from PIL import Image, ImageDraw
        img = Image.new("RGB", (320, 320), color=(24, 28, 36))
        draw = ImageDraw.Draw(img)
        draw.polygon([(130, 110), (130, 210), (210, 160)], fill=(255, 255, 255))
        img.save(dest_thumb_path, "JPEG", quality=85)
    except Exception as e:
        logger.warning("Failed to generate video thumbnail for %s: %s", src_path, e)


def safe_file_response(folder: Path, filename: str, mime_type: str = ""):
    clean_name = Path(filename).name
    target_path = (folder / clean_name).resolve()
    if not str(target_path).startswith(str(folder.resolve())):
        raise HTTPException(status_code=400, detail="Invalid filename.")
    if not target_path.is_file():
        raise HTTPException(status_code=404, detail="File not found.")
    return FileResponse(target_path, media_type=mime_type or None)


def range_requests_video_response(request: Request, video_path: Path, mime_type: str):
    clean_name = video_path.name
    if not video_path.is_file():
        raise HTTPException(status_code=404, detail="Video file not found.")

    file_size = video_path.stat().st_size
    range_header = request.headers.get("range")

    if not range_header:
        return FileResponse(video_path, media_type=mime_type or "video/mp4")

    try:
        range_val = range_header.strip().lower().replace("bytes=", "")
        parts = range_val.split("-")
        start = int(parts[0]) if parts[0] else 0
        end = int(parts[1]) if len(parts) > 1 and parts[1] else file_size - 1
    except ValueError:
        raise HTTPException(status_code=416, detail="Invalid Range header")

    if start >= file_size or end >= file_size or start > end:
        raise HTTPException(
            status_code=416,
            detail="Requested range not satisfiable",
            headers={"Content-Range": f"bytes */{file_size}"},
        )

    chunk_size = (end - start) + 1

    def iterfile():
        with open(video_path, "rb") as f:
            f.seek(start)
            bytes_left = chunk_size
            while bytes_left > 0:
                chunk = f.read(min(1024 * 64, bytes_left))
                if not chunk:
                    break
                bytes_left -= len(chunk)
                yield chunk

    headers = {
        "Content-Range": f"bytes {start}-{end}/{file_size}",
        "Accept-Ranges": "bytes",
        "Content-Length": str(chunk_size),
        "Content-Type": mime_type or "video/mp4",
    }
    return StreamingResponse(
        iterfile(),
        status_code=206,
        headers=headers,
        media_type=mime_type or "video/mp4",
    )


# --- IMAGE API ENDPOINTS ---
@app.post("/api/images/upload", dependencies=[Depends(require_admin_auth)])
async def upload_image(request: Request, file: UploadFile = File(...)) -> dict[str, Any]:
    if not file or not file.filename:
        raise HTTPException(status_code=400, detail="No file provided.")

    ext = Path(file.filename).suffix.lower()
    if ext not in {".jpg", ".jpeg", ".png", ".webp", ".gif"}:
        raise HTTPException(status_code=400, detail="Unsupported image file format.")

    unique_id = str(uuid.uuid4())
    secure_filename = f"{unique_id}{ext}"
    dest_path = IMAGES_DIR / secure_filename
    thumb_path = IMAGES_THUMB_DIR / secure_filename

    content = await file.read()
    if len(content) > 15 * 1024 * 1024:
        raise HTTPException(status_code=400, detail="Image exceeds 15MB size limit.")

    with open(dest_path, "wb") as f:
        f.write(content)

    generate_image_thumb(dest_path, thumb_path)

    base_url = str(request.base_url).rstrip("/")
    media_url = f"{base_url}/api/images/{secure_filename}"
    thumb_url = f"{base_url}/api/images/thumbnails/{secure_filename}"
    mime_type = file.content_type or "image/jpeg"
    file_size = len(content)

    try:
        with db_connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO media_metadata (
                        id, media_type, filename, storage_path, media_url, thumbnail_url, mime_type, file_size
                    ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
                    """,
                    (unique_id, "image", secure_filename, str(dest_path), media_url, thumb_url, mime_type, file_size),
                )
            conn.commit()
    except (DatabaseConnectionError, DatabaseConfigError, pymysql.MySQLError) as e:
        logger.warning("Database unavailable during image upload metadata save: %s", e)

    return {
        "id": unique_id,
        "media_type": "image",
        "filename": secure_filename,
        "media_url": media_url,
        "thumbnail_url": thumb_url,
        "mime_type": mime_type,
        "file_size": file_size,
    }

def get_admin_identifier(authorization: str | None) -> str:
    if not authorization:
        return "admin"
    parts = authorization.strip().split()
    if len(parts) == 2:
        token = parts[1]
        return f"admin_{token[:6]}"
    return "admin"


def log_deletion_audit(
    cur: pymysql.cursors.Cursor,
    content_type: str,
    content_id: str,
    admin_identifier: str = "admin",
    details: str = "",
) -> None:
    try:
        audit_id = str(uuid.uuid4())
        now_m = now_millis()
        cur.execute(
            """
            INSERT INTO deletion_audit_logs (
                id, content_type, content_id, admin_identifier, details, deleted_at_millis
            ) VALUES (%s, %s, %s, %s, %s, %s)
            """,
            (audit_id, content_type, content_id, admin_identifier[:110], details[:500], now_m),
        )
    except Exception as e:
        logger.warning("Failed to record deletion audit log: %s", e)


def trigger_realtime_notification(
    cur: pymysql.cursors.Cursor,
    user_phone: str,
    title: str,
    body: str,
    notif_type: str = "general",
    post_id: str = "",
) -> None:
    try:
        notif_id = str(uuid.uuid4())
        now_m = now_millis()
        cur.execute(
            """
            INSERT INTO notifications (id, user_phone, title, body, type, post_id, is_read, created_at_millis)
            VALUES (%s, %s, %s, %s, %s, %s, 0, %s)
            """,
            (notif_id, user_phone, title[:240], body[:900], notif_type[:60], post_id[:60], now_m),
        )
    except Exception as e:
        logger.warning("Failed to record realtime notification in MySQL: %s", e)


def cleanup_media_file_and_metadata(cur: pymysql.cursors.Cursor, media_url_or_filename: str) -> None:
    if not media_url_or_filename or not media_url_or_filename.strip():
        return
    clean = media_url_or_filename.strip()
    raw_name = Path(clean).name
    if not raw_name:
        return

    # Security path validation: restrict to file basename only
    filename = Path(raw_name).name

    target_dirs = []
    media_type = None

    if "/api/images/" in clean or (clean.endswith((".jpg", ".jpeg", ".png", ".webp")) and not ("/posters/" in clean or "/videos/" in clean)):
        target_dirs.append((IMAGES_DIR, filename))
        target_dirs.append((IMAGES_THUMB_DIR, filename))
        media_type = "image"
    elif "/api/posters/" in clean or "/posters/" in clean:
        target_dirs.append((POSTERS_DIR, filename))
        target_dirs.append((POSTERS_THUMB_DIR, filename))
        media_type = "poster"
    elif "/api/videos/" in clean or "/videos/" in clean or clean.endswith((".mp4", ".mov", ".mkv", ".webm", ".3gp")):
        target_dirs.append((VIDEOS_DIR, filename))
        thumb_name = Path(filename).stem + ".jpg"
        target_dirs.append((VIDEOS_THUMB_DIR, thumb_name))
        media_type = "video"
    else:
        target_dirs.append((IMAGES_DIR, filename))
        target_dirs.append((IMAGES_THUMB_DIR, filename))
        target_dirs.append((POSTERS_DIR, filename))
        target_dirs.append((POSTERS_THUMB_DIR, filename))
        target_dirs.append((VIDEOS_DIR, filename))
        target_dirs.append((VIDEOS_THUMB_DIR, Path(filename).stem + ".jpg"))

    # Force garbage collection to release any lingering Pillow/file handles on Windows
    import gc
    gc.collect()

    # Unlink physical files safely
    for folder, fname in target_dirs:
        try:
            file_p = (folder / fname).resolve()
            if file_p.is_file() and file_p.is_relative_to(folder.resolve()):
                try:
                    file_p.unlink()
                except PermissionError:
                    gc.collect()
                    import time
                    time.sleep(0.05)
                    if file_p.is_file():
                        file_p.unlink()
        except Exception as e:
            logger.warning("Could not delete file %s: %s", fname, e)

    # Delete from media_metadata SQL table
    try:
        cur.execute("DELETE FROM media_metadata WHERE filename = %s OR filename = %s", (filename, Path(filename).stem + ".jpg"))
        cur.execute("DELETE FROM media_metadata WHERE media_url LIKE %s", (f"%{filename}%",))
    except Exception as e:
        logger.warning("Could not delete media_metadata for %s: %s", filename, e)


@app.get("/api/images/{filename}")
def get_image(filename: str):
    return safe_file_response(IMAGES_DIR, filename)

@app.get("/api/images/thumbnails/{filename}")
def get_image_thumbnail(filename: str):
    return safe_file_response(IMAGES_THUMB_DIR, filename)

@app.delete("/api/images/{filename}", dependencies=[Depends(require_admin_auth)])
def delete_image(filename: str, authorization: str | None = Header(default=None)) -> dict[str, bool]:
    admin_id = get_admin_identifier(authorization)
    clean_name = Path(filename).name
    with db_connection() as conn:
        with conn.cursor() as cur:
            cleanup_media_file_and_metadata(cur, f"/api/images/{clean_name}")
            log_deletion_audit(cur, "image", clean_name, admin_id, f"Deleted image file: {clean_name}")
        conn.commit()
    return {"ok": True}


# --- POSTER API ENDPOINTS ---
@app.post("/api/posters/upload", dependencies=[Depends(require_admin_auth)])
async def upload_poster(request: Request, file: UploadFile = File(...)) -> dict[str, Any]:
    if not file or not file.filename:
        raise HTTPException(status_code=400, detail="No file provided.")

    ext = Path(file.filename).suffix.lower()
    if ext not in {".jpg", ".jpeg", ".png", ".webp"}:
        raise HTTPException(status_code=400, detail="Unsupported poster file format.")

    unique_id = str(uuid.uuid4())
    secure_filename = f"{unique_id}{ext}"
    dest_path = POSTERS_DIR / secure_filename
    thumb_path = POSTERS_THUMB_DIR / secure_filename

    with open(dest_path, "wb") as f:
        shutil.copyfileobj(file.file, f)

    file_size = dest_path.stat().st_size
    if file_size > 15 * 1024 * 1024:
        dest_path.unlink(missing_ok=True)
        raise HTTPException(status_code=400, detail="Poster exceeds 15MB size limit.")

    generate_image_thumb(dest_path, thumb_path)

    base_url = str(request.base_url).rstrip("/")
    media_url = f"{base_url}/api/posters/{secure_filename}"
    thumb_url = f"{base_url}/api/posters/thumbnails/{secure_filename}"
    mime_type = file.content_type or "image/jpeg"

    try:
        with db_connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO media_metadata (
                        id, media_type, filename, storage_path, media_url, thumbnail_url, mime_type, file_size
                    ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
                    """,
                    (unique_id, "poster", secure_filename, str(dest_path), media_url, thumb_url, mime_type, file_size),
                )
            conn.commit()
    except (DatabaseConnectionError, DatabaseConfigError, pymysql.MySQLError) as e:
        logger.warning("Database unavailable during poster upload metadata save: %s", e)

    return {
        "id": unique_id,
        "media_type": "poster",
        "filename": secure_filename,
        "media_url": media_url,
        "thumbnail_url": thumb_url,
        "mime_type": mime_type,
        "file_size": file_size,
    }

@app.get("/api/posters/{filename}")
def get_poster(filename: str):
    return safe_file_response(POSTERS_DIR, filename)

@app.get("/api/posters/thumbnails/{filename}")
def get_poster_thumbnail(filename: str):
    return safe_file_response(POSTERS_THUMB_DIR, filename)

@app.delete("/api/posters/{filename}", dependencies=[Depends(require_admin_auth)])
def delete_poster(filename: str, authorization: str | None = Header(default=None)) -> dict[str, bool]:
    admin_id = get_admin_identifier(authorization)
    clean_name = Path(filename).name
    with db_connection() as conn:
        with conn.cursor() as cur:
            cleanup_media_file_and_metadata(cur, f"/api/posters/{clean_name}")
            log_deletion_audit(cur, "poster", clean_name, admin_id, f"Deleted poster file: {clean_name}")
        conn.commit()
    return {"ok": True}


# --- VIDEO API ENDPOINTS ---
@app.post("/api/videos/upload", dependencies=[Depends(require_admin_auth)])
async def upload_video(
    request: Request,
    file: UploadFile = File(...),
    duration: str = Query(default=""),
) -> dict[str, Any]:
    if not file or not file.filename:
        raise HTTPException(status_code=400, detail="No file provided.")

    ext = Path(file.filename).suffix.lower()
    if ext not in {".mp4", ".webm", ".mov", ".mkv", ".3gp", ".avi"}:
        raise HTTPException(status_code=400, detail="Unsupported video file format.")

    unique_id = str(uuid.uuid4())
    secure_filename = f"{unique_id}{ext}"
    dest_path = VIDEOS_DIR / secure_filename
    thumb_path = VIDEOS_THUMB_DIR / f"{unique_id}.jpg"

    with open(dest_path, "wb") as f:
        shutil.copyfileobj(file.file, f)

    file_size = dest_path.stat().st_size
    if file_size > 100 * 1024 * 1024:
        dest_path.unlink(missing_ok=True)
        raise HTTPException(status_code=400, detail="Video exceeds 100MB size limit.")

    generate_video_thumb(dest_path, thumb_path)

    base_url = str(request.base_url).rstrip("/")
    media_url = f"{base_url}/api/videos/{secure_filename}"
    thumb_url = f"{base_url}/api/videos/thumbnails/{unique_id}.jpg"
    mime_type = file.content_type or "video/mp4"

    try:
        with db_connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    """
                    INSERT INTO media_metadata (
                        id, media_type, filename, storage_path, media_url, thumbnail_url, mime_type, file_size
                    ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
                    """,
                    (unique_id, "video", secure_filename, str(dest_path), media_url, thumb_url, mime_type, file_size),
                )
            conn.commit()
    except (DatabaseConnectionError, DatabaseConfigError, pymysql.MySQLError) as e:
        logger.warning("Database unavailable during video upload metadata save: %s", e)

    return {
        "id": unique_id,
        "media_type": "video",
        "filename": secure_filename,
        "media_url": media_url,
        "thumbnail_url": thumb_url,
        "mime_type": mime_type,
        "file_size": file_size,
        "duration": duration,
    }

@app.get("/api/videos/{filename}")
def get_video(filename: str, request: Request):
    clean_name = Path(filename).name
    video_path = VIDEOS_DIR / clean_name
    ext = video_path.suffix.lower()
    mime = "video/mp4"
    if ext == ".webm":
        mime = "video/webm"
    elif ext == ".mov":
        mime = "video/quicktime"
    elif ext == ".mkv":
        mime = "video/x-matroska"
    return range_requests_video_response(request, video_path, mime)

@app.get("/api/videos/thumbnails/{filename}")
def get_video_thumbnail(filename: str):
    return safe_file_response(VIDEOS_THUMB_DIR, filename)

@app.delete("/api/videos/{filename}", dependencies=[Depends(require_admin_auth)])
def delete_video(filename: str, authorization: str | None = Header(default=None)) -> dict[str, bool]:
    admin_id = get_admin_identifier(authorization)
    clean_name = Path(filename).name
    with db_connection() as conn:
        with conn.cursor() as cur:
            cleanup_media_file_and_metadata(cur, f"/api/videos/{clean_name}")
            log_deletion_audit(cur, "video", clean_name, admin_id, f"Deleted video file: {clean_name}")
        conn.commit()
    return {"ok": True}


# --- HEALTH CHECK & EXISTING ENDPOINTS ---
@app.get("/health")
def health_check() -> JSONResponse:
    db_name = (os.getenv("DB_NAME") or os.getenv("MYSQL_DATABASE") or "").strip()
    try:
        config = _resolve_mysql_config()
        db_name = config.database
        with db_connection() as conn:
            with conn.cursor() as cur:
                cur.execute("SELECT 1")
                cur.fetchone()
        return JSONResponse(
            status_code=200,
            content={
                "status": "ok",
                "database": "connected",
                "databaseName": db_name,
            },
        )
    except DatabaseConfigError as exc:
        return JSONResponse(
            status_code=503,
            content={
                "status": "error",
                "database": "misconfigured",
                "databaseName": exc.database_name or db_name,
                "error": exc.message,
            },
        )
    except DatabaseConnectionError as exc:
        return JSONResponse(
            status_code=503,
            content={
                "status": "error",
                "database": exc.reason,
                "databaseName": exc.database_name or db_name,
                "error": exc.message,
            },
        )


@app.get("/api/realtime/stream")
async def realtime_stream(request: Request) -> EventSourceResponse:
    async def event_generator():
        last_seen_id = 0
        try:
            with db_connection() as conn:
                with conn.cursor() as cur:
                    cur.execute("SELECT MAX(id) FROM db_change_logs")
                    row = cur.fetchone()
                    if row:
                        last_seen_id = (row["MAX(id)"] if isinstance(row, dict) else row[0]) or 0
        except Exception as e:
            logger.warning("Failed to initialize last_seen_id for SSE stream: %s", e)

        yield {
            "event": "connected",
            "data": json.dumps({"connected": True, "lastEventId": last_seen_id})
        }

        while True:
            if await request.is_disconnected():
                break

            try:
                new_logs = []
                with db_connection() as conn:
                    with conn.cursor() as cur:
                        cur.execute(
                            """
                            SELECT id, table_name, row_id, action, created_at_millis
                            FROM db_change_logs
                            WHERE id > %s
                            ORDER BY id ASC
                            LIMIT 50
                            """,
                            (last_seen_id,),
                        )
                        rows = cur.fetchall()
                        for r in rows:
                            log_id = r["id"] if isinstance(r, dict) else r[0]
                            table_name = r["table_name"] if isinstance(r, dict) else r[1]
                            row_id = r["row_id"] if isinstance(r, dict) else r[2]
                            action = r["action"] if isinstance(r, dict) else r[3]
                            millis = r["created_at_millis"] if isinstance(r, dict) else r[4]

                            last_seen_id = max(last_seen_id, log_id)

                            entity_data = None
                            if action != "DELETE" and table_name == "posts":
                                cur.execute(
                                    """
                                    SELECT id, type, author_name, author_title, author_avatar, client_timestamp,
                                           title, content, image_url, video_duration, video_tagline, video_url,
                                           category, likes_count, comments_count, shares_count, created_at_millis
                                    FROM posts WHERE id = %s
                                    """,
                                    (row_id,)
                                )
                                post_row = cur.fetchone()
                                if post_row:
                                    entity_data = map_post_row(post_row)

                            new_logs.append({
                                "eventId": log_id,
                                "tableName": table_name,
                                "rowId": row_id,
                                "action": action,
                                "createdAtMillis": millis,
                                "data": entity_data
                            })

                for event in new_logs:
                    yield {
                        "event": "message",
                        "id": str(event["eventId"]),
                        "data": json.dumps(event)
                    }

            except Exception as e:
                logger.warning("Error in SSE loop: %s", e)

            await asyncio.sleep(1)

    return EventSourceResponse(event_generator())


@app.get("/api/realtime/sync")
def get_missed_changes(since_event_id: int = Query(default=0, ge=0)) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT id, table_name, row_id, action, created_at_millis
                FROM db_change_logs
                WHERE id > %s
                ORDER BY id ASC
                LIMIT 200
                """,
                (since_event_id,),
            )
            rows = cur.fetchall()

    changes = []
    for r in rows:
        log_id = r["id"] if isinstance(r, dict) else r[0]
        table_name = r["table_name"] if isinstance(r, dict) else r[1]
        row_id = r["row_id"] if isinstance(r, dict) else r[2]
        action = r["action"] if isinstance(r, dict) else r[3]
        millis = r["created_at_millis"] if isinstance(r, dict) else r[4]

        changes.append({
            "eventId": log_id,
            "tableName": table_name,
            "rowId": row_id,
            "action": action,
            "createdAtMillis": millis
        })

    return {"changes": changes, "latestEventId": changes[-1]["eventId"] if changes else since_event_id}


@app.get("/posts")
def list_posts(
    limit: int = Query(default=50, ge=1, le=100),
) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT id, type, author_name, author_title, author_avatar, client_timestamp,
                       title, content, image_url, video_duration, video_tagline, video_url,
                       category, likes_count, comments_count, shares_count, created_at_millis
                FROM posts
                ORDER BY created_at_millis DESC
                LIMIT %s
                """,
                (limit,),
            )
            rows = cur.fetchall()

    return {"posts": [map_post_row(row) for row in rows]}


@app.post("/posts", status_code=201, dependencies=[Depends(require_admin_auth)])
def create_post(payload: PostCreateRequest) -> dict[str, Any]:
    post_type = trim_max(payload.type, 16) or "POST"
    author_name = trim_max(payload.authorName, 120) or "Community"
    author_title = trim_max(payload.authorTitle, 160)
    author_avatar = trim_max(payload.authorAvatar, 1024)
    title = trim_max(payload.title, 255)
    content = trim_max(payload.content, 10_000)
    image_url = trim_max(payload.imageUrl, 1024)
    video_duration = trim_max(payload.videoDuration, 32)
    video_tagline = trim_max(payload.videoTagline, 255)
    video_url = trim_max(payload.videoUrl, 1024)
    category = trim_max(payload.category, 64) or "General"

    if not title and not content and not image_url and not video_url:
        raise HTTPException(
            status_code=400,
            detail="Post must contain at least a title, content, image, or video.",
        )

    client_timestamp = safe_int(
        payload.clientTimestamp if payload.clientTimestamp is not None else now_millis(),
        now_millis(),
        0,
    )

    likes_count = safe_int(payload.likesCount, 0, 0, MAX_COUNTER_VALUE)
    comments_count = safe_int(payload.commentsCount, 0, 0, MAX_COUNTER_VALUE)
    shares_count = safe_int(payload.sharesCount, 0, 0, MAX_COUNTER_VALUE)

    created_at_millis = now_millis()
    post_id = payload.id.strip() if payload.id and payload.id.strip() else str(uuid.uuid4())

    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                INSERT INTO posts (
                    id, type, author_name, author_title, author_avatar, client_timestamp,
                    title, content, image_url, video_duration, video_tagline, video_url,
                    category, likes_count, comments_count, shares_count, created_at_millis
                ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
                ON DUPLICATE KEY UPDATE
                    title = VALUES(title),
                    content = VALUES(content),
                    image_url = VALUES(image_url),
                    video_url = VALUES(video_url),
                    updated_at = CURRENT_TIMESTAMP
                """,
                (
                    post_id,
                    post_type,
                    author_name,
                    author_title,
                    author_avatar,
                    client_timestamp,
                    title,
                    content,
                    image_url,
                    video_duration,
                    video_tagline,
                    video_url,
                    category,
                    likes_count,
                    comments_count,
                    shares_count,
                    created_at_millis,
                ),
            )
            trigger_realtime_notification(
                cur,
                user_phone="",
                title=f"New Mission Post: {title[:50]}" if title else "New Mission Post",
                body=content[:100] if content else "Check out the latest post on Mission No Caste!",
                notif_type="post",
                post_id=post_id,
            )
        conn.commit()

    return {"id": post_id, "createdAtMillis": created_at_millis}


@app.patch("/posts/{post_id}/likes")
def update_likes(post_id: str, payload: LikesUpdateRequest) -> dict[str, Any]:
    likes_count = safe_int(payload.likesCount, 0, 0, MAX_COUNTER_VALUE)
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE posts SET likes_count = %s WHERE id = %s",
                (likes_count, post_id),
            )
        conn.commit()
    return {"ok": True, "likesCount": likes_count}


@app.post("/posts/{post_id}/like")
def like_post(post_id: str) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE posts SET likes_count = likes_count + 1 WHERE id = %s",
                (post_id,),
            )
            cur.execute("SELECT likes_count FROM posts WHERE id = %s", (post_id,))
            row = cur.fetchone()
            likes = 0
            if row:
                likes = row["likes_count"] if isinstance(row, dict) else row[0]
        conn.commit()
    return {"ok": True, "postId": post_id, "likesCount": likes}


@app.delete("/posts/{post_id}/like")
def unlike_post(post_id: str) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE posts SET likes_count = GREATEST(likes_count - 1, 0) WHERE id = %s",
                (post_id,),
            )
            cur.execute("SELECT likes_count FROM posts WHERE id = %s", (post_id,))
            row = cur.fetchone()
            likes = 0
            if row:
                likes = row["likes_count"] if isinstance(row, dict) else row[0]
        conn.commit()
    return {"ok": True, "postId": post_id, "likesCount": likes}


@app.post("/posts/{post_id}/share")
def share_post(post_id: str) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE posts SET shares_count = shares_count + 1 WHERE id = %s",
                (post_id,),
            )
            cur.execute("SELECT shares_count FROM posts WHERE id = %s", (post_id,))
            row = cur.fetchone()
            shares = 0
            if row:
                shares = row["shares_count"] if isinstance(row, dict) else row[0]
            trigger_realtime_notification(
                cur,
                user_phone="",
                title="Post Shared",
                body=f"Post {post_id[:8]} was shared by a community member.",
                notif_type="share",
                post_id=post_id,
            )
        conn.commit()
    return {"ok": True, "postId": post_id, "sharesCount": shares}


@app.patch("/posts/{post_id}/comments-count")
def update_comments_count(post_id: str, payload: CommentsCountUpdateRequest) -> dict[str, Any]:
    comments_count = safe_int(payload.commentsCount, 0, 0, MAX_COUNTER_VALUE)
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE posts SET comments_count = %s WHERE id = %s",
                (comments_count, post_id),
            )
        conn.commit()
    return {"ok": True, "commentsCount": comments_count}


@app.delete("/posts/{post_id}", dependencies=[Depends(require_admin_auth)])
def delete_post(post_id: str, authorization: str | None = Header(default=None)) -> dict[str, Any]:
    admin_id = get_admin_identifier(authorization)
    with db_connection() as conn:
        try:
            with conn.cursor() as cur:
                # 1. Fetch image_url and video_url before post deletion
                cur.execute("SELECT id, image_url, video_url, title FROM posts WHERE id = %s", (post_id,))
                row = cur.fetchone()
                if not row:
                    return {"ok": True, "message": "Post already deleted", "deletedId": post_id}

                if isinstance(row, dict):
                    image_url = row.get("image_url", "")
                    video_url = row.get("video_url", "")
                    title = row.get("title", "")
                else:
                    _, image_url, video_url, title = row

                # 2. Delete associated media files from server storage & media_metadata
                if image_url:
                    cleanup_media_file_and_metadata(cur, image_url)
                if video_url:
                    cleanup_media_file_and_metadata(cur, video_url)

                # 3. Delete comments associated with this post
                cur.execute("DELETE FROM comments WHERE post_id = %s", (post_id,))

                # 4. Delete post record
                cur.execute("DELETE FROM posts WHERE id = %s", (post_id,))

                # 5. Insert audit log
                log_deletion_audit(cur, "post", post_id, admin_id, f"Deleted post: {title[:100]}")

            conn.commit()
        except Exception as e:
            conn.rollback()
            logger.error("Failed to delete post %s: %s", post_id, e)
            raise HTTPException(status_code=500, detail=f"Database post deletion error: {e}")
    return {"ok": True, "deletedId": post_id}


@app.get("/posts/{post_id}/comments")
def list_comments(post_id: str, limit: int = Query(default=150, ge=1, le=300)) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT id, post_id, author_name, comment_text, client_timestamp, likes_count,
                       parent_remote_id, reply_to_author_name, created_at_millis
                FROM comments
                WHERE post_id = %s
                ORDER BY created_at_millis ASC
                LIMIT %s
                """,
                (post_id, limit),
            )
            rows = cur.fetchall()
    return {"comments": [map_comment_row(row) for row in rows]}


@app.post("/posts/{post_id}/comments", status_code=201)
def create_comment(post_id: str, payload: CommentCreateRequest) -> dict[str, Any]:
    author_name = trim_max(payload.authorName, 100) or "Community"
    comment_text = trim_max(payload.commentText, 1000)
    if not comment_text:
        raise HTTPException(status_code=400, detail="Comment text cannot be empty.")

    parent_remote_id = trim_max(payload.parentRemoteId, 120)
    reply_to_author_name = trim_max(payload.replyToAuthorName, 100)
    client_timestamp = safe_int(
        payload.clientTimestamp if payload.clientTimestamp is not None else now_millis(),
        now_millis(),
        0,
    )
    created_at_millis = now_millis()
    comment_id = str(uuid.uuid4())

    with db_connection() as conn:
        try:
            with conn.cursor() as cur:
                cur.execute("SELECT 1 FROM posts WHERE id = %s", (post_id,))
                if cur.fetchone() is None:
                    conn.rollback()
                    raise HTTPException(status_code=404, detail="Post not found.")

                cur.execute(
                    """
                    INSERT INTO comments (
                        id, post_id, author_name, comment_text, client_timestamp, likes_count,
                        parent_remote_id, reply_to_author_name, created_at_millis
                    ) VALUES (%s, %s, %s, %s, %s, 0, %s, %s, %s)
                    """,
                    (
                        comment_id,
                        post_id,
                        author_name,
                        comment_text,
                        client_timestamp,
                        parent_remote_id,
                        reply_to_author_name,
                        created_at_millis,
                    ),
                )
                cur.execute(
                    """
                    UPDATE posts
                    SET comments_count = (SELECT COUNT(*) FROM comments WHERE post_id = %s)
                    WHERE id = %s
                    """,
                    (post_id, post_id),
                )
                trigger_realtime_notification(
                    cur,
                    user_phone="",
                    title=f"New Comment by {author_name}",
                    body=comment_text[:100],
                    notif_type="comment",
                    post_id=post_id,
                )
            conn.commit()
        except HTTPException:
            raise
        except Exception:
            conn.rollback()
            raise

    return {"id": comment_id, "createdAtMillis": created_at_millis}


@app.delete(
    "/posts/{post_id}/comments/{comment_id}",
    dependencies=[Depends(require_admin_auth)],
)
def delete_comment(post_id: str, comment_id: str, authorization: str | None = Header(default=None)) -> dict[str, Any]:
    admin_id = get_admin_identifier(authorization)
    with db_connection() as conn:
        try:
            with conn.cursor() as cur:
                # 1. Delete comment and any child replies
                cur.execute("DELETE FROM comments WHERE id = %s OR parent_remote_id = %s", (comment_id, comment_id))

                # 2. Update post comments count
                cur.execute(
                    """
                    UPDATE posts
                    SET comments_count = (SELECT COUNT(*) FROM comments WHERE post_id = %s)
                    WHERE id = %s
                    """,
                    (post_id, post_id),
                )

                # 3. Insert audit log
                log_deletion_audit(cur, "comment", comment_id, admin_id, f"Deleted comment {comment_id} on post {post_id}")

            conn.commit()
        except Exception as e:
            conn.rollback()
            logger.error("Failed to delete comment %s: %s", comment_id, e)
            raise HTTPException(status_code=500, detail=f"Database comment deletion error: {e}")
    return {"ok": True, "deletedCommentId": comment_id}


@app.post("/posts/{post_id}/comments/{comment_id}/like")
@app.post("/api/comments/{comment_id}/like")
def like_comment(comment_id: str, post_id: str = "") -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE comments SET likes_count = likes_count + 1 WHERE id = %s",
                (comment_id,),
            )
            cur.execute("SELECT likes_count FROM comments WHERE id = %s", (comment_id,))
            row = cur.fetchone()
            likes = 0
            if row:
                likes = row["likes_count"] if isinstance(row, dict) else row[0]
        conn.commit()
    return {"ok": True, "commentId": comment_id, "likesCount": likes}


@app.delete("/posts/{post_id}/comments/{comment_id}/like")
@app.delete("/api/comments/{comment_id}/like")
def unlike_comment(comment_id: str, post_id: str = "") -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "UPDATE comments SET likes_count = GREATEST(likes_count - 1, 0) WHERE id = %s",
                (comment_id,),
            )
            cur.execute("SELECT likes_count FROM comments WHERE id = %s", (comment_id,))
            row = cur.fetchone()
            likes = 0
            if row:
                likes = row["likes_count"] if isinstance(row, dict) else row[0]
        conn.commit()
    return {"ok": True, "commentId": comment_id, "likesCount": likes}


@app.get("/api/deletions/sync")
def list_recent_deletions(since_millis: int = Query(default=0, ge=0)) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT content_type, content_id, deleted_at_millis
                FROM deletion_audit_logs
                WHERE deleted_at_millis > %s
                ORDER BY deleted_at_millis DESC
                LIMIT 200
                """,
                (since_millis,),
            )
            rows = cur.fetchall()
    deletions = []
    for r in rows:
        if isinstance(r, dict):
            deletions.append({
                "type": str(r.get("content_type", "")),
                "id": str(r.get("content_id", "")),
                "deletedAtMillis": safe_int(r.get("deleted_at_millis"), 0)
            })
        elif isinstance(r, (tuple, list)):
            deletions.append({
                "type": str(r[0]),
                "id": str(r[1]),
                "deletedAtMillis": safe_int(r[2], 0)
            })
    return {"deletions": deletions}


@app.get("/users", dependencies=[Depends(require_admin_auth)])
def list_users(limit: int = Query(default=100, ge=1, le=500)) -> dict[str, Any]:
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT phone_number, name, created_at_millis
                FROM users
                ORDER BY created_at_millis DESC
                LIMIT %s
                """,
                (limit,),
            )
            rows = cur.fetchall()
    return {"users": [map_user_row(row) for row in rows]}


@app.get("/users/{phone_number}", dependencies=[Depends(require_admin_auth)])
def get_user(phone_number: str) -> dict[str, Any]:
    clean_phone = re.sub(r"\D+", "", phone_number or "")[:20]
    if len(clean_phone) < 8:
        raise HTTPException(status_code=400, detail="Valid phone number is required.")
    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT phone_number, name, created_at_millis
                FROM users
                WHERE phone_number = %s
                """,
                (clean_phone,),
            )
            row = cur.fetchone()
    if row is None:
        raise HTTPException(status_code=404, detail="User not found.")
    return {"user": map_user_row(row)}


@app.post("/users")
def save_user(payload: UserContactRequest) -> JSONResponse:
    name = trim_max(payload.name, 100)
    phone = re.sub(r"\D+", "", payload.phoneNumber or "")[:20]

    if len(name) < 2 or len(phone) < 8:
        raise HTTPException(
            status_code=400,
            detail="Valid name and phone number are required.",
        )

    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                INSERT INTO users (phone_number, name, created_at_millis)
                VALUES (%s, %s, %s)
                ON DUPLICATE KEY UPDATE name = VALUES(name)
                """,
                (phone, name, now_millis()),
            )
            inserted = cur.rowcount > 0
        conn.commit()

    return JSONResponse(
        status_code=201 if inserted else 200,
        content={"id": phone, "saved": True},
    )


@app.post("/admin/login")
@app.post("/admin/login/")
@app.post("/api/admin/login")
@app.post("/api/admin/login/")
def admin_login(payload: AdminLoginPayload, request: Request) -> dict[str, Any]:
    username = payload.username.strip()
    password = payload.password.strip()

    if not username or not password:
        raise HTTPException(status_code=400, detail="Username and password are required.")

    rate_key = f"{request.client.host if request.client else 'unknown'}:{username}"
    check_login_rate_limit(rate_key)

    # Query MySQL admins table exclusively
    try:
        with db_connection() as conn:
            with conn.cursor() as cur:
                cur.execute(
                    "SELECT username, password, api_token FROM admins WHERE username = %s",
                    (username,),
                )
                row = cur.fetchone()
                if row:
                    db_user = row["username"] if isinstance(row, dict) else row[0]
                    db_pass = row["password"] if isinstance(row, dict) else row[1]

                    if verify_password(password, db_pass):
                        # Generate a fresh cryptographically secure session token on every login
                        new_token = secrets.token_urlsafe(32)

                        # Hash legacy plaintext password automatically
                        new_pass_hash = db_pass if db_pass.startswith("pbkdf2:sha256:") else hash_password(password)

                        cur.execute(
                            "UPDATE admins SET password = %s, api_token = %s WHERE username = %s",
                            (new_pass_hash, new_token, db_user),
                        )
                        conn.commit()
                        reset_failed_login(rate_key)

                        return {
                            "ok": True,
                            "username": db_user,
                            "apiToken": new_token,
                            "message": "Admin login successful",
                        }
    except HTTPException:
        raise
    except Exception as e:
        logger.warning("Database query failed during admin login: %s", e)

    record_failed_login(rate_key)
    raise HTTPException(status_code=401, detail="Invalid admin username or password.")


@app.post("/admin/logout")
@app.post("/api/admin/logout")
def admin_logout(authorization: str | None = Header(default=None)) -> dict[str, Any]:
    if not authorization:
        return {"ok": True, "message": "Admin session token cleared."}

    parts = authorization.strip().split()
    if len(parts) == 2 and parts[0].lower() == "bearer":
        token = parts[1].strip()
        if token:
            try:
                with db_connection() as conn:
                    with conn.cursor() as cur:
                        cur.execute(
                            "UPDATE admins SET api_token = '' WHERE api_token = %s",
                            (token,)
                        )
                        conn.commit()
            except Exception as e:
                logger.warning("Database error during admin logout token revocation: %s", e)

    return {"ok": True, "message": "Admin session token revoked on server."}


@app.post("/admin/change-password")
@app.post("/api/admin/change-password")
def change_admin_password(
    payload: ChangePasswordPayload,
    authorization: str | None = Header(default=None),
) -> dict[str, Any]:
    username = payload.username.strip()
    current_pass = payload.currentPassword.strip()
    new_pass = payload.newPassword.strip()

    if not username or not current_pass or not new_pass:
        raise HTTPException(status_code=400, detail="Current and new passwords are required.")

    if len(new_pass) < 6:
        raise HTTPException(status_code=400, detail="New password must be at least 6 characters long.")

    with db_connection() as conn:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT username, password FROM admins WHERE username = %s",
                (username,),
            )
            row = cur.fetchone()
            if not row:
                raise HTTPException(status_code=404, detail="Admin user not found.")

            db_user = row["username"] if isinstance(row, dict) else row[0]
            db_pass = row["password"] if isinstance(row, dict) else row[1]

            if not verify_password(current_pass, db_pass):
                raise HTTPException(status_code=401, detail="Current password is incorrect.")

            # Hash new password and revoke ALL previous session tokens
            new_hash = hash_password(new_pass)
            revoked_new_token = secrets.token_urlsafe(32)

            cur.execute(
                "UPDATE admins SET password = %s, api_token = %s WHERE username = %s",
                (new_hash, revoked_new_token, db_user),
            )
            conn.commit()

            log_deletion_audit(cur, "post", "password_changed", db_user, "Admin password updated and previous session tokens revoked.")

    return {
        "ok": True,
        "message": "Password updated successfully. All previous sessions revoked.",
        "apiToken": revoked_new_token,
    }
