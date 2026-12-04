-- Mission No Caste — MariaDB 10.11+ Schema (UTF-8 / utf8mb4)
-- Import this file directly in phpMyAdmin (Import tab -> Choose File -> Go).

CREATE DATABASE IF NOT EXISTS `mission_no_caste`
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE `mission_no_caste`;

CREATE TABLE IF NOT EXISTS `posts` (
  `id` VARCHAR(64) NOT NULL,
  `type` VARCHAR(16) NOT NULL DEFAULT 'POST',
  `author_name` VARCHAR(120) NOT NULL DEFAULT '',
  `author_title` VARCHAR(160) NOT NULL DEFAULT '',
  `author_avatar` VARCHAR(1024) NOT NULL DEFAULT '',
  `client_timestamp` BIGINT NOT NULL DEFAULT 0,
  `title` VARCHAR(255) NOT NULL DEFAULT '',
  `content` TEXT NOT NULL,
  `image_url` VARCHAR(1024) NOT NULL DEFAULT '',
  `video_duration` VARCHAR(32) NOT NULL DEFAULT '',
  `video_tagline` VARCHAR(255) NOT NULL DEFAULT '',
  `video_url` VARCHAR(1024) NOT NULL DEFAULT '',
  `category` VARCHAR(64) NOT NULL DEFAULT 'General',
  `likes_count` INT NOT NULL DEFAULT 0,
  `comments_count` INT NOT NULL DEFAULT 0,
  `shares_count` INT NOT NULL DEFAULT 0,
  `created_at_millis` BIGINT NOT NULL,
  `created_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_posts_created_at_millis` (`created_at_millis` DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `comments` (
  `id` VARCHAR(64) NOT NULL,
  `post_id` VARCHAR(64) NOT NULL,
  `author_name` VARCHAR(120) NOT NULL DEFAULT 'Community',
  `comment_text` TEXT NOT NULL,
  `client_timestamp` BIGINT NOT NULL DEFAULT 0,
  `likes_count` INT NOT NULL DEFAULT 0,
  `parent_remote_id` VARCHAR(120) NOT NULL DEFAULT '',
  `reply_to_author_name` VARCHAR(120) NOT NULL DEFAULT '',
  `created_at_millis` BIGINT NOT NULL,
  `created_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_comments_post_created` (`post_id`, `created_at_millis` ASC),
  CONSTRAINT `fk_comments_post`
    FOREIGN KEY (`post_id`) REFERENCES `posts` (`id`)
    ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `users` (
  `phone_number` VARCHAR(24) NOT NULL,
  `name` VARCHAR(120) NOT NULL,
  `created_at_millis` BIGINT NOT NULL,
  `created_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`phone_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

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

CREATE TABLE IF NOT EXISTS `deletion_audit_logs` (
  `id` VARCHAR(64) NOT NULL,
  `content_type` ENUM('post', 'comment', 'image', 'poster', 'video') NOT NULL,
  `content_id` VARCHAR(128) NOT NULL,
  `admin_identifier` VARCHAR(120) NOT NULL DEFAULT 'admin',
  `details` VARCHAR(512) NOT NULL DEFAULT '',
  `deleted_at_millis` BIGINT NOT NULL,
  `created_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_deletion_audit_created` (`deleted_at_millis` DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `admins` (
  `username` VARCHAR(120) NOT NULL,
  `password` VARCHAR(255) NOT NULL,
  `api_token` VARCHAR(255) NOT NULL DEFAULT '',
  `created_at_millis` BIGINT NOT NULL,
  `created_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`username`),
  KEY `idx_admin_token` (`api_token`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO `admins` (`username`, `password`, `api_token`, `created_at_millis`)
VALUES ('Jeevan', '12345', 'MySuperSecretToken123', 1796276430000)
ON DUPLICATE KEY UPDATE `password` = VALUES(`password`), `api_token` = VALUES(`api_token`);

-- Recommended: Create a dedicated least-privilege database user instead of root@localhost.
-- Replace 'CHANGE_ME_STRONG_PASSWORD' before running in phpMyAdmin SQL tab:
--
-- CREATE USER IF NOT EXISTS 'mission_app'@'127.0.0.1' IDENTIFIED BY 'CHANGE_ME_STRONG_PASSWORD';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON `mission_no_caste`.* TO 'mission_app'@'127.0.0.1';
-- FLUSH PRIVILEGES;
