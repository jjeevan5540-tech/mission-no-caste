-- phpMyAdmin SQL Dump
-- version 5.2.1
-- https://www.phpmyadmin.net/
--
-- Host: localhost:3306
-- Server version: 5.6.48 / 8.0 / MariaDB 10.11+
-- PHP Version: 8.2.11

SET FOREIGN_KEY_CHECKS = 0;
SET SQL_MODE = "NO_AUTO_VALUE_ON_ZERO";
START TRANSACTION;
SET time_zone = "+00:00";

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!40101 SET NAMES utf8mb4 */;

--
-- Database: `mission_no_caste`
--

CREATE DATABASE IF NOT EXISTS `mission_no_caste`
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE `mission_no_caste`;

-- --------------------------------------------------------

--
-- Table structure for table `admins`
--

CREATE TABLE IF NOT EXISTS `admins` (
  `username` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL,
  `password` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `api_token` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `created_at_millis` bigint(20) NOT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`username`),
  KEY `idx_admin_token` (`api_token`(191))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

--
-- Dumping data for table `admins`
--

INSERT INTO `admins` (`username`, `password`, `api_token`, `created_at_millis`, `created_at`) VALUES
('vervenest', 'pbkdf2:sha256:100000$0d4798623d9fb88d00f6de1530b9f2e7$31a30468cf2d5fc1f5eb04f52532f9a215a3b440452dd6b26b59afaf5156e66b', '', 1796276430000, CURRENT_TIMESTAMP),
('vervenesttest', 'pbkdf2:sha256:100000$0d4798623d9fb88d00f6de1530b9f2e7$31a30468cf2d5fc1f5eb04f52532f9a215a3b440452dd6b26b59afaf5156e66b', '', 1796276430000, CURRENT_TIMESTAMP)
ON DUPLICATE KEY UPDATE `password` = VALUES(`password`), `api_token` = VALUES(`api_token`);

-- --------------------------------------------------------

--
-- Table structure for table `posts`
--

CREATE TABLE IF NOT EXISTS `posts` (
  `id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `type` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'POST',
  `author_name` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `author_title` varchar(160) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `author_avatar` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `client_timestamp` bigint(20) NOT NULL DEFAULT '0',
  `title` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `content` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `image_url` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `video_duration` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `video_tagline` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `video_url` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `category` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'General',
  `likes_count` int(11) NOT NULL DEFAULT '0',
  `comments_count` int(11) NOT NULL DEFAULT '0',
  `shares_count` int(11) NOT NULL DEFAULT '0',
  `created_at_millis` bigint(20) NOT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_posts_created_at_millis` (`created_at_millis`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- --------------------------------------------------------

--
-- Table structure for table `comments`
--

CREATE TABLE IF NOT EXISTS `comments` (
  `id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `post_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `author_name` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'Community',
  `comment_text` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `client_timestamp` bigint(20) NOT NULL DEFAULT '0',
  `likes_count` int(11) NOT NULL DEFAULT '0',
  `parent_remote_id` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `reply_to_author_name` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `created_at_millis` bigint(20) NOT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_comments_post_created` (`post_id`,`created_at_millis`),
  CONSTRAINT `fk_comments_post` FOREIGN KEY (`post_id`) REFERENCES `posts` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- --------------------------------------------------------

--
-- Table structure for table `deletion_audit_logs`
--

CREATE TABLE IF NOT EXISTS `deletion_audit_logs` (
  `id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `content_type` enum('post','comment','image','poster','video') COLLATE utf8mb4_unicode_ci NOT NULL,
  `content_id` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL,
  `admin_identifier` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'admin',
  `details` varchar(512) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `deleted_at_millis` bigint(20) NOT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_deletion_audit_created` (`deleted_at_millis`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- --------------------------------------------------------

--
-- Table structure for table `media_metadata`
--

CREATE TABLE IF NOT EXISTS `media_metadata` (
  `id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `media_type` enum('image','poster','video') COLLATE utf8mb4_unicode_ci NOT NULL,
  `filename` varchar(190) COLLATE utf8mb4_unicode_ci NOT NULL,
  `storage_path` varchar(512) COLLATE utf8mb4_unicode_ci NOT NULL,
  `media_url` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL,
  `thumbnail_url` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `mime_type` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `file_size` bigint(20) NOT NULL DEFAULT '0',
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_media_type_filename` (`media_type`,`filename`),
  KEY `idx_media_created` (`media_type`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- --------------------------------------------------------

--
-- Table structure for table `users`
--

CREATE TABLE IF NOT EXISTS `users` (
  `phone_number` varchar(24) COLLATE utf8mb4_unicode_ci NOT NULL,
  `name` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL,
  `fcm_token` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `created_at_millis` bigint(20) NOT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`phone_number`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `notifications` (
  `id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_phone` varchar(24) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `title` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `body` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `type` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'general',
  `post_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '',
  `is_read` tinyint(1) NOT NULL DEFAULT 0,
  `created_at_millis` bigint(20) NOT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_notif_phone_created` (`user_phone`, `created_at_millis`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- --------------------------------------------------------

--
-- Table structure for table `db_change_logs`
--

CREATE TABLE IF NOT EXISTS `db_change_logs` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `table_name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `row_id` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL,
  `action` enum('INSERT','UPDATE','DELETE') COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at_millis` bigint(20) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_change_logs_id` (`id`),
  KEY `idx_change_logs_millis` (`created_at_millis`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

COMMIT;
SET FOREIGN_KEY_CHECKS = 1;

/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
