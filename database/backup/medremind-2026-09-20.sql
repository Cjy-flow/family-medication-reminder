-- MySQL dump 10.13  Distrib 8.4.9, for Win64 (x86_64)
--
-- Host: localhost    Database: medremind
-- ------------------------------------------------------
-- Server version	8.4.9

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;

--
-- Current Database: `medremind`
--

CREATE DATABASE /*!32312 IF NOT EXISTS*/ `medremind` /*!40100 DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci */ /*!80016 DEFAULT ENCRYPTION='N' */;

USE `medremind`;

--
-- Table structure for table `ai_citations`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `ai_citations` (
  `id` char(36) NOT NULL,
  `ai_message_id` char(36) NOT NULL,
  `source_id` char(36) NOT NULL,
  `excerpt` varchar(1000) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_message_source` (`ai_message_id`,`source_id`),
  KEY `fk_ai_citation_source` (`source_id`),
  CONSTRAINT `fk_ai_citation_message` FOREIGN KEY (`ai_message_id`) REFERENCES `ai_messages` (`id`),
  CONSTRAINT `fk_ai_citation_source` FOREIGN KEY (`source_id`) REFERENCES `ai_sources` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `ai_citations`
--

LOCK TABLES `ai_citations` WRITE;
/*!40000 ALTER TABLE `ai_citations` DISABLE KEYS */;
/*!40000 ALTER TABLE `ai_citations` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `ai_conversations`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `ai_conversations` (
  `id` char(36) NOT NULL,
  `profile_id` char(36) NOT NULL,
  `requester_id` char(36) NOT NULL,
  `provider` varchar(32) NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_ai_conversation_profile` (`profile_id`),
  KEY `fk_ai_conversation_requester` (`requester_id`),
  CONSTRAINT `fk_ai_conversation_profile` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `fk_ai_conversation_requester` FOREIGN KEY (`requester_id`) REFERENCES `users` (`id`),
  CONSTRAINT `ai_conversations_chk_1` CHECK ((`provider` in (_utf8mb4'EXTERNAL_API',_utf8mb4'OLLAMA'))),
  CONSTRAINT `ai_conversations_chk_2` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'CLOSED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `ai_conversations`
--

LOCK TABLES `ai_conversations` WRITE;
/*!40000 ALTER TABLE `ai_conversations` DISABLE KEYS */;
/*!40000 ALTER TABLE `ai_conversations` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `ai_messages`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `ai_messages` (
  `id` char(36) NOT NULL,
  `conversation_id` char(36) NOT NULL,
  `role` varchar(16) NOT NULL,
  `content` text NOT NULL,
  `refusal_reason` varchar(64) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_ai_message_conversation` (`conversation_id`),
  CONSTRAINT `fk_ai_message_conversation` FOREIGN KEY (`conversation_id`) REFERENCES `ai_conversations` (`id`),
  CONSTRAINT `ai_messages_chk_1` CHECK ((`role` in (_utf8mb4'USER',_utf8mb4'ASSISTANT',_utf8mb4'SYSTEM')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `ai_messages`
--

LOCK TABLES `ai_messages` WRITE;
/*!40000 ALTER TABLE `ai_messages` DISABLE KEYS */;
/*!40000 ALTER TABLE `ai_messages` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `ai_sources`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `ai_sources` (
  `id` char(36) NOT NULL,
  `source_type` varchar(32) NOT NULL,
  `source_title` varchar(200) NOT NULL,
  `source_version` varchar(64) DEFAULT NULL,
  `reviewer_name` varchar(100) DEFAULT NULL,
  `institution_name` varchar(160) DEFAULT NULL,
  `source_ref_id` char(36) DEFAULT NULL,
  `published_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  CONSTRAINT `ai_sources_chk_1` CHECK ((`source_type` in (_utf8mb4'PRESCRIPTION',_utf8mb4'LEAFLET',_utf8mb4'AUTHORIZED_FAMILY_CONTENT',_utf8mb4'SYSTEM_NOTICE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `ai_sources`
--

LOCK TABLES `ai_sources` WRITE;
/*!40000 ALTER TABLE `ai_sources` DISABLE KEYS */;
/*!40000 ALTER TABLE `ai_sources` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `alarm_actions`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `alarm_actions` (
  `id` char(36) NOT NULL,
  `alarm_id` char(36) NOT NULL,
  `operator_id` char(36) NOT NULL,
  `action` varchar(32) NOT NULL,
  `result_note` varchar(1000) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_alarm_action_alarm` (`alarm_id`),
  KEY `fk_alarm_action_operator` (`operator_id`),
  CONSTRAINT `fk_alarm_action_alarm` FOREIGN KEY (`alarm_id`) REFERENCES `security_alarms` (`id`),
  CONSTRAINT `fk_alarm_action_operator` FOREIGN KEY (`operator_id`) REFERENCES `users` (`id`),
  CONSTRAINT `alarm_actions_chk_1` CHECK ((`action` in (_utf8mb4'START_PROCESSING',_utf8mb4'CLOSE',_utf8mb4'MARK_FALSE_POSITIVE',_utf8mb4'ESCALATE',_utf8mb4'KEEP_RESTRICTED',_utf8mb4'LIFT_RESTRICTION')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `alarm_actions`
--

LOCK TABLES `alarm_actions` WRITE;
/*!40000 ALTER TABLE `alarm_actions` DISABLE KEYS */;
/*!40000 ALTER TABLE `alarm_actions` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `audit_logs`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `audit_logs` (
  `id` char(36) NOT NULL,
  `actor_id` char(36) DEFAULT NULL,
  `actor_role` varchar(32) DEFAULT NULL,
  `action` varchar(100) NOT NULL,
  `resource_type` varchar(64) NOT NULL,
  `resource_id` char(36) DEFAULT NULL,
  `request_id` varchar(64) DEFAULT NULL,
  `result` varchar(24) NOT NULL,
  `summary` json DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_audit_actor` (`actor_id`),
  KEY `idx_audit_resource` (`resource_type`,`resource_id`,`created_at`),
  CONSTRAINT `fk_audit_actor` FOREIGN KEY (`actor_id`) REFERENCES `users` (`id`),
  CONSTRAINT `audit_logs_chk_1` CHECK ((`result` in (_utf8mb4'SUCCESS',_utf8mb4'DENIED',_utf8mb4'FAILED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `audit_logs`
--

LOCK TABLES `audit_logs` WRITE;
/*!40000 ALTER TABLE `audit_logs` DISABLE KEYS */;
/*!40000 ALTER TABLE `audit_logs` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `care_authorizations`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `care_authorizations` (
  `id` char(36) NOT NULL,
  `family_relation_id` char(36) NOT NULL,
  `permission_code` varchar(48) NOT NULL,
  `granted_by` char(36) NOT NULL,
  `granted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `expires_at` datetime DEFAULT NULL,
  `revoked_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_relation_permission` (`family_relation_id`,`permission_code`),
  KEY `fk_care_auth_granter` (`granted_by`),
  CONSTRAINT `fk_care_auth_granter` FOREIGN KEY (`granted_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_care_auth_relation` FOREIGN KEY (`family_relation_id`) REFERENCES `family_relations` (`id`),
  CONSTRAINT `care_authorizations_chk_1` CHECK ((`permission_code` in (_utf8mb4'VIEW_PROFILE',_utf8mb4'VIEW_REMINDERS',_utf8mb4'ADD_OTC_REMINDER',_utf8mb4'EDIT_OWN_REMINDER',_utf8mb4'DELETE_OWN_REMINDER',_utf8mb4'CONFIRM_MEDICATION',_utf8mb4'VIEW_MEDICATION_RECORDS',_utf8mb4'MANAGE_EMERGENCY_CONTACT')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `care_authorizations`
--

LOCK TABLES `care_authorizations` WRITE;
/*!40000 ALTER TABLE `care_authorizations` DISABLE KEYS */;
/*!40000 ALTER TABLE `care_authorizations` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `doctor_credential_reviews`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `doctor_credential_reviews` (
  `id` char(36) NOT NULL,
  `doctor_id` char(36) NOT NULL,
  `reviewer_id` char(36) NOT NULL,
  `action` varchar(24) NOT NULL,
  `comment` varchar(500) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_credential_review_doctor` (`doctor_id`),
  KEY `fk_credential_review_reviewer` (`reviewer_id`),
  CONSTRAINT `fk_credential_review_doctor` FOREIGN KEY (`doctor_id`) REFERENCES `doctor_profiles` (`id`),
  CONSTRAINT `fk_credential_review_reviewer` FOREIGN KEY (`reviewer_id`) REFERENCES `users` (`id`),
  CONSTRAINT `doctor_credential_reviews_chk_1` CHECK ((`action` in (_utf8mb4'SUBMITTED',_utf8mb4'APPROVED',_utf8mb4'REJECTED',_utf8mb4'SUSPENDED',_utf8mb4'LEFT')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `doctor_credential_reviews`
--

LOCK TABLES `doctor_credential_reviews` WRITE;
/*!40000 ALTER TABLE `doctor_credential_reviews` DISABLE KEYS */;
/*!40000 ALTER TABLE `doctor_credential_reviews` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `doctor_institution_bindings`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `doctor_institution_bindings` (
  `id` char(36) NOT NULL,
  `doctor_id` char(36) NOT NULL,
  `institution_id` char(36) NOT NULL,
  `is_primary` tinyint(1) NOT NULL DEFAULT '1',
  `status` varchar(24) NOT NULL DEFAULT 'PENDING',
  `valid_from` date DEFAULT NULL,
  `valid_to` date DEFAULT NULL,
  `reviewed_by` char(36) DEFAULT NULL,
  `reviewed_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_doctor_institution` (`doctor_id`,`institution_id`),
  KEY `fk_doctor_binding_institution` (`institution_id`),
  KEY `fk_doctor_binding_reviewer` (`reviewed_by`),
  CONSTRAINT `fk_doctor_binding_doctor` FOREIGN KEY (`doctor_id`) REFERENCES `doctor_profiles` (`id`),
  CONSTRAINT `fk_doctor_binding_institution` FOREIGN KEY (`institution_id`) REFERENCES `medical_institutions` (`id`),
  CONSTRAINT `fk_doctor_binding_reviewer` FOREIGN KEY (`reviewed_by`) REFERENCES `users` (`id`),
  CONSTRAINT `doctor_institution_bindings_chk_1` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED',_utf8mb4'SUSPENDED',_utf8mb4'ENDED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `doctor_institution_bindings`
--

LOCK TABLES `doctor_institution_bindings` WRITE;
/*!40000 ALTER TABLE `doctor_institution_bindings` DISABLE KEYS */;
/*!40000 ALTER TABLE `doctor_institution_bindings` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `doctor_profiles`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `doctor_profiles` (
  `id` char(36) NOT NULL,
  `user_id` char(36) NOT NULL,
  `real_name` varchar(100) NOT NULL,
  `department` varchar(100) NOT NULL,
  `title` varchar(100) NOT NULL,
  `credential_number_masked` varchar(64) NOT NULL,
  `proof_file_key` varchar(255) DEFAULT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'NOT_SUBMITTED',
  `valid_from` date DEFAULT NULL,
  `valid_to` date DEFAULT NULL,
  `version` bigint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `user_id` (`user_id`),
  CONSTRAINT `fk_doctor_profile_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `doctor_profiles_chk_1` CHECK ((`status` in (_utf8mb4'NOT_SUBMITTED',_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED',_utf8mb4'SUSPENDED',_utf8mb4'LEFT')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='医生资料和资格状态';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `doctor_profiles`
--

LOCK TABLES `doctor_profiles` WRITE;
/*!40000 ALTER TABLE `doctor_profiles` DISABLE KEYS */;
/*!40000 ALTER TABLE `doctor_profiles` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `family_invitations`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `family_invitations` (
  `id` char(36) NOT NULL,
  `inviter_id` char(36) NOT NULL,
  `invitee_id` char(36) NOT NULL,
  `profile_id` char(36) NOT NULL,
  `proposed_relation` varchar(32) NOT NULL,
  `invitation_code` varchar(64) NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING',
  `expires_at` datetime NOT NULL,
  `accepted_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `invitation_code` (`invitation_code`),
  KEY `fk_family_inviter` (`inviter_id`),
  KEY `fk_family_invitee` (`invitee_id`),
  KEY `fk_family_invitation_profile` (`profile_id`),
  CONSTRAINT `fk_family_invitation_profile` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `fk_family_invitee` FOREIGN KEY (`invitee_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_family_inviter` FOREIGN KEY (`inviter_id`) REFERENCES `users` (`id`),
  CONSTRAINT `family_invitations_chk_1` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'ACCEPTED',_utf8mb4'REJECTED',_utf8mb4'EXPIRED',_utf8mb4'REVOKED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `family_invitations`
--

LOCK TABLES `family_invitations` WRITE;
/*!40000 ALTER TABLE `family_invitations` DISABLE KEYS */;
/*!40000 ALTER TABLE `family_invitations` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `family_relations`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `family_relations` (
  `id` char(36) NOT NULL,
  `profile_id` char(36) NOT NULL,
  `related_user_id` char(36) NOT NULL,
  `relation_type` varchar(32) NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `confirmed_by` char(36) NOT NULL,
  `confirmed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `ended_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_profile_related_user` (`profile_id`,`related_user_id`),
  KEY `fk_family_relation_user` (`related_user_id`),
  KEY `fk_family_relation_confirmer` (`confirmed_by`),
  CONSTRAINT `fk_family_relation_confirmer` FOREIGN KEY (`confirmed_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_family_relation_profile` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `fk_family_relation_user` FOREIGN KEY (`related_user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `family_relations_chk_1` CHECK ((`relation_type` in (_utf8mb4'SELF',_utf8mb4'PARENT',_utf8mb4'CHILD',_utf8mb4'SPOUSE',_utf8mb4'RELATIVE',_utf8mb4'CAREGIVER'))),
  CONSTRAINT `family_relations_chk_2` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'REVOKED',_utf8mb4'ENDED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `family_relations`
--

LOCK TABLES `family_relations` WRITE;
/*!40000 ALTER TABLE `family_relations` DISABLE KEYS */;
/*!40000 ALTER TABLE `family_relations` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `flyway_schema_history`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `flyway_schema_history` (
  `installed_rank` int NOT NULL,
  `version` varchar(50) DEFAULT NULL,
  `description` varchar(200) NOT NULL,
  `type` varchar(20) NOT NULL,
  `script` varchar(1000) NOT NULL,
  `checksum` int DEFAULT NULL,
  `installed_by` varchar(100) NOT NULL,
  `installed_on` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `execution_time` int NOT NULL,
  `success` tinyint(1) NOT NULL,
  PRIMARY KEY (`installed_rank`),
  KEY `flyway_schema_history_s_idx` (`success`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `flyway_schema_history`
--

LOCK TABLES `flyway_schema_history` WRITE;
/*!40000 ALTER TABLE `flyway_schema_history` DISABLE KEYS */;
INSERT INTO `flyway_schema_history` VALUES (1,'1','<< Flyway Baseline >>','BASELINE','<< Flyway Baseline >>',NULL,'root','2026-09-18 20:16:28',0,1);
/*!40000 ALTER TABLE `flyway_schema_history` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `login_logs`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `login_logs` (
  `id` char(36) NOT NULL,
  `user_id` char(36) DEFAULT NULL,
  `login_name` varchar(64) NOT NULL,
  `result` varchar(24) NOT NULL,
  `ip_hash` char(64) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_login_log_user` (`user_id`),
  CONSTRAINT `fk_login_log_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `login_logs_chk_1` CHECK ((`result` in (_utf8mb4'SUCCESS',_utf8mb4'FAILED',_utf8mb4'LOGOUT')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `login_logs`
--

LOCK TABLES `login_logs` WRITE;
/*!40000 ALTER TABLE `login_logs` DISABLE KEYS */;
/*!40000 ALTER TABLE `login_logs` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medical_institutions`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medical_institutions` (
  `id` char(36) NOT NULL,
  `name` varchar(160) NOT NULL,
  `institution_code` varchar(64) NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `created_by` char(36) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `institution_code` (`institution_code`),
  KEY `fk_institution_creator` (`created_by`),
  CONSTRAINT `fk_institution_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`),
  CONSTRAINT `medical_institutions_chk_1` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'INACTIVE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medical_institutions`
--

LOCK TABLES `medical_institutions` WRITE;
/*!40000 ALTER TABLE `medical_institutions` DISABLE KEYS */;
/*!40000 ALTER TABLE `medical_institutions` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medication_plans`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medication_plans` (
  `id` char(36) NOT NULL,
  `profile_id` char(36) NOT NULL,
  `medicine_id` char(36) NOT NULL,
  `source_type` varchar(24) NOT NULL,
  `prescription_version_id` char(36) DEFAULT NULL,
  `special_request_id` char(36) DEFAULT NULL,
  `created_by` char(36) NOT NULL,
  `dosage_text` varchar(200) DEFAULT NULL,
  `frequency_text` varchar(200) DEFAULT NULL,
  `schedule_rule` json NOT NULL,
  `start_date` date NOT NULL,
  `end_date` date DEFAULT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_plan_profile` (`profile_id`),
  KEY `fk_plan_medicine` (`medicine_id`),
  KEY `fk_plan_prescription_version` (`prescription_version_id`),
  KEY `fk_plan_special_request` (`special_request_id`),
  KEY `fk_plan_creator` (`created_by`),
  CONSTRAINT `fk_plan_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_plan_medicine` FOREIGN KEY (`medicine_id`) REFERENCES `medicines` (`id`),
  CONSTRAINT `fk_plan_prescription_version` FOREIGN KEY (`prescription_version_id`) REFERENCES `prescription_versions` (`id`),
  CONSTRAINT `fk_plan_profile` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `fk_plan_special_request` FOREIGN KEY (`special_request_id`) REFERENCES `special_medicine_requests` (`id`),
  CONSTRAINT `medication_plans_chk_1` CHECK ((`source_type` in (_utf8mb4'DOCTOR_PRESCRIPTION',_utf8mb4'GUARDIAN_OTC',_utf8mb4'SELF_OTC',_utf8mb4'SPECIAL_PROOF'))),
  CONSTRAINT `medication_plans_chk_2` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'STOPPED',_utf8mb4'EXPIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='服务层限制处方/特殊药品提醒的剂量字段来源';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medication_plans`
--

LOCK TABLES `medication_plans` WRITE;
/*!40000 ALTER TABLE `medication_plans` DISABLE KEYS */;
/*!40000 ALTER TABLE `medication_plans` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medication_profiles`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medication_profiles` (
  `id` char(36) NOT NULL,
  `owner_user_id` char(36) DEFAULT NULL,
  `profile_type` varchar(24) NOT NULL,
  `display_name` varchar(100) NOT NULL,
  `birth_date` date DEFAULT NULL,
  `primary_contact_user_id` char(36) DEFAULT NULL,
  `emergency_contact_name` varchar(100) DEFAULT NULL,
  `emergency_contact_phone_masked` varchar(32) DEFAULT NULL,
  `created_by` char(36) NOT NULL,
  `creation_reason` varchar(300) NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_profile_owner` (`owner_user_id`),
  KEY `fk_profile_contact` (`primary_contact_user_id`),
  KEY `fk_profile_creator` (`created_by`),
  CONSTRAINT `fk_profile_contact` FOREIGN KEY (`primary_contact_user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_profile_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_profile_owner` FOREIGN KEY (`owner_user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `medication_profiles_chk_1` CHECK ((`profile_type` in (_utf8mb4'SELF',_utf8mb4'DEPENDENT',_utf8mb4'MIXED'))),
  CONSTRAINT `medication_profiles_chk_2` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'ARCHIVED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medication_profiles`
--

LOCK TABLES `medication_profiles` WRITE;
/*!40000 ALTER TABLE `medication_profiles` DISABLE KEYS */;
/*!40000 ALTER TABLE `medication_profiles` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medication_records`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medication_records` (
  `id` char(36) NOT NULL,
  `reminder_task_id` char(36) NOT NULL,
  `action` varchar(24) NOT NULL,
  `actor_id` char(36) NOT NULL,
  `actor_role` varchar(32) NOT NULL,
  `actual_at` datetime NOT NULL,
  `note` varchar(500) DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_medication_record_task` (`reminder_task_id`),
  KEY `fk_medication_record_actor` (`actor_id`),
  CONSTRAINT `fk_medication_record_actor` FOREIGN KEY (`actor_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_medication_record_task` FOREIGN KEY (`reminder_task_id`) REFERENCES `reminder_tasks` (`id`),
  CONSTRAINT `medication_records_chk_1` CHECK ((`action` in (_utf8mb4'TAKEN',_utf8mb4'MISSED',_utf8mb4'SKIPPED',_utf8mb4'POSTPONED',_utf8mb4'PARTIAL')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='追加式事实记录，禁止 UPDATE/DELETE';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medication_records`
--

LOCK TABLES `medication_records` WRITE;
/*!40000 ALTER TABLE `medication_records` DISABLE KEYS */;
/*!40000 ALTER TABLE `medication_records` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medicine_categories`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medicine_categories` (
  `id` char(36) NOT NULL,
  `code` varchar(64) NOT NULL,
  `name` varchar(100) NOT NULL,
  `category_type` varchar(32) NOT NULL,
  `active_version` int NOT NULL DEFAULT '1',
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `created_by` char(36) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `code` (`code`),
  KEY `fk_category_creator` (`created_by`),
  CONSTRAINT `fk_category_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`),
  CONSTRAINT `medicine_categories_chk_1` CHECK ((`category_type` in (_utf8mb4'OTC',_utf8mb4'PRESCRIPTION',_utf8mb4'SPECIAL',_utf8mb4'CONTROLLED'))),
  CONSTRAINT `medicine_categories_chk_2` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'INACTIVE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medicine_categories`
--

LOCK TABLES `medicine_categories` WRITE;
/*!40000 ALTER TABLE `medicine_categories` DISABLE KEYS */;
/*!40000 ALTER TABLE `medicine_categories` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medicine_category_versions`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medicine_category_versions` (
  `id` char(36) NOT NULL,
  `category_id` char(36) NOT NULL,
  `version_number` int NOT NULL,
  `basis` varchar(500) NOT NULL,
  `effective_from` datetime NOT NULL,
  `effective_to` datetime DEFAULT NULL,
  `created_by` char(36) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_category_version` (`category_id`,`version_number`),
  KEY `fk_category_version_creator` (`created_by`),
  CONSTRAINT `fk_category_version_category` FOREIGN KEY (`category_id`) REFERENCES `medicine_categories` (`id`),
  CONSTRAINT `fk_category_version_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medicine_category_versions`
--

LOCK TABLES `medicine_category_versions` WRITE;
/*!40000 ALTER TABLE `medicine_category_versions` DISABLE KEYS */;
/*!40000 ALTER TABLE `medicine_category_versions` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medicine_leaflets`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medicine_leaflets` (
  `id` char(36) NOT NULL,
  `medicine_id` char(36) NOT NULL,
  `title` varchar(200) NOT NULL,
  `content` text NOT NULL,
  `version_label` varchar(64) NOT NULL,
  `reviewed_by` char(36) NOT NULL,
  `published_at` datetime NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PUBLISHED',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_leaflet_version` (`medicine_id`,`version_label`),
  KEY `fk_leaflet_reviewer` (`reviewed_by`),
  CONSTRAINT `fk_leaflet_medicine` FOREIGN KEY (`medicine_id`) REFERENCES `medicines` (`id`),
  CONSTRAINT `fk_leaflet_reviewer` FOREIGN KEY (`reviewed_by`) REFERENCES `users` (`id`),
  CONSTRAINT `medicine_leaflets_chk_1` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'PUBLISHED',_utf8mb4'RETIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medicine_leaflets`
--

LOCK TABLES `medicine_leaflets` WRITE;
/*!40000 ALTER TABLE `medicine_leaflets` DISABLE KEYS */;
/*!40000 ALTER TABLE `medicine_leaflets` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `medicines`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `medicines` (
  `id` char(36) NOT NULL,
  `generic_name` varchar(160) NOT NULL,
  `display_name` varchar(160) NOT NULL,
  `category_id` char(36) NOT NULL,
  `category_version` int NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PUBLISHED',
  `created_by` char(36) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_medicine_category` (`category_id`),
  KEY `fk_medicine_creator` (`created_by`),
  CONSTRAINT `fk_medicine_category` FOREIGN KEY (`category_id`) REFERENCES `medicine_categories` (`id`),
  CONSTRAINT `fk_medicine_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`),
  CONSTRAINT `medicines_chk_1` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'PUBLISHED',_utf8mb4'RETIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `medicines`
--

LOCK TABLES `medicines` WRITE;
/*!40000 ALTER TABLE `medicines` DISABLE KEYS */;
/*!40000 ALTER TABLE `medicines` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `patient_doctor_relations`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `patient_doctor_relations` (
  `id` char(36) NOT NULL,
  `profile_id` char(36) NOT NULL,
  `doctor_id` char(36) NOT NULL,
  `applicant_id` char(36) NOT NULL,
  `confirmer_id` char(36) DEFAULT NULL,
  `relation_type` varchar(24) NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING',
  `requested_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `confirmed_at` datetime DEFAULT NULL,
  `start_at` datetime DEFAULT NULL,
  `end_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_profile_doctor` (`profile_id`,`doctor_id`),
  KEY `fk_patient_doctor_applicant` (`applicant_id`),
  KEY `fk_patient_doctor_confirmer` (`confirmer_id`),
  KEY `idx_patient_doctor_active` (`doctor_id`,`profile_id`,`status`),
  CONSTRAINT `fk_patient_doctor_applicant` FOREIGN KEY (`applicant_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_patient_doctor_confirmer` FOREIGN KEY (`confirmer_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_patient_doctor_doctor` FOREIGN KEY (`doctor_id`) REFERENCES `doctor_profiles` (`id`),
  CONSTRAINT `fk_patient_doctor_profile` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `patient_doctor_relations_chk_1` CHECK ((`relation_type` in (_utf8mb4'PATIENT_REQUEST',_utf8mb4'AUTH_CODE',_utf8mb4'ADMIN_MANAGED'))),
  CONSTRAINT `patient_doctor_relations_chk_2` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'ACTIVE',_utf8mb4'REJECTED',_utf8mb4'EXPIRED',_utf8mb4'ENDED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `patient_doctor_relations`
--

LOCK TABLES `patient_doctor_relations` WRITE;
/*!40000 ALTER TABLE `patient_doctor_relations` DISABLE KEYS */;
/*!40000 ALTER TABLE `patient_doctor_relations` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `prescription_reviews`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `prescription_reviews` (
  `id` char(36) NOT NULL,
  `prescription_version_id` char(36) NOT NULL,
  `reviewer_doctor_id` char(36) NOT NULL,
  `decision` varchar(24) NOT NULL,
  `opinion` varchar(1000) DEFAULT NULL,
  `reviewed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_version_reviewer` (`prescription_version_id`,`reviewer_doctor_id`),
  KEY `fk_prescription_review_doctor` (`reviewer_doctor_id`),
  CONSTRAINT `fk_prescription_review_doctor` FOREIGN KEY (`reviewer_doctor_id`) REFERENCES `doctor_profiles` (`id`),
  CONSTRAINT `fk_prescription_review_version` FOREIGN KEY (`prescription_version_id`) REFERENCES `prescription_versions` (`id`),
  CONSTRAINT `prescription_reviews_chk_1` CHECK ((`decision` in (_utf8mb4'APPROVED',_utf8mb4'REJECTED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='服务层必须校验审核人与创建医生不同';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `prescription_reviews`
--

LOCK TABLES `prescription_reviews` WRITE;
/*!40000 ALTER TABLE `prescription_reviews` DISABLE KEYS */;
/*!40000 ALTER TABLE `prescription_reviews` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `prescription_versions`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `prescription_versions` (
  `id` char(36) NOT NULL,
  `prescription_id` char(36) NOT NULL,
  `version_number` int NOT NULL,
  `medicine_id` char(36) NOT NULL,
  `dosage_text` varchar(200) NOT NULL,
  `frequency_text` varchar(200) NOT NULL,
  `schedule_rule` json NOT NULL,
  `duration_days` int DEFAULT NULL,
  `notes` varchar(1000) DEFAULT NULL,
  `created_by` char(36) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_prescription_version` (`prescription_id`,`version_number`),
  KEY `fk_prescription_version_medicine` (`medicine_id`),
  KEY `fk_prescription_version_creator` (`created_by`),
  CONSTRAINT `fk_prescription_version_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_prescription_version_medicine` FOREIGN KEY (`medicine_id`) REFERENCES `medicines` (`id`),
  CONSTRAINT `fk_prescription_version_prescription` FOREIGN KEY (`prescription_id`) REFERENCES `prescriptions` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='已审核版本永不覆盖';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `prescription_versions`
--

LOCK TABLES `prescription_versions` WRITE;
/*!40000 ALTER TABLE `prescription_versions` DISABLE KEYS */;
/*!40000 ALTER TABLE `prescription_versions` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `prescriptions`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `prescriptions` (
  `id` char(36) NOT NULL,
  `profile_id` char(36) NOT NULL,
  `doctor_id` char(36) NOT NULL,
  `institution_id` char(36) NOT NULL,
  `current_version_id` char(36) DEFAULT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'DRAFT',
  `effective_from` datetime DEFAULT NULL,
  `effective_to` datetime DEFAULT NULL,
  `stopped_at` datetime DEFAULT NULL,
  `created_by` char(36) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `version` bigint NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  KEY `fk_prescription_profile` (`profile_id`),
  KEY `fk_prescription_doctor` (`doctor_id`),
  KEY `fk_prescription_institution` (`institution_id`),
  KEY `fk_prescription_creator` (`created_by`),
  KEY `fk_prescription_current_version` (`current_version_id`),
  CONSTRAINT `fk_prescription_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_prescription_current_version` FOREIGN KEY (`current_version_id`) REFERENCES `prescription_versions` (`id`),
  CONSTRAINT `fk_prescription_doctor` FOREIGN KEY (`doctor_id`) REFERENCES `doctor_profiles` (`id`),
  CONSTRAINT `fk_prescription_institution` FOREIGN KEY (`institution_id`) REFERENCES `medical_institutions` (`id`),
  CONSTRAINT `fk_prescription_profile` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `prescriptions_chk_1` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'PENDING_REVIEW',_utf8mb4'APPROVED',_utf8mb4'REJECTED',_utf8mb4'PENDING_EFFECTIVE',_utf8mb4'ACTIVE',_utf8mb4'PENDING_STOP',_utf8mb4'STOPPED',_utf8mb4'EXPIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `prescriptions`
--

LOCK TABLES `prescriptions` WRITE;
/*!40000 ALTER TABLE `prescriptions` DISABLE KEYS */;
/*!40000 ALTER TABLE `prescriptions` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `refresh_tokens`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `refresh_tokens` (
  `id` char(36) NOT NULL,
  `user_id` char(36) NOT NULL,
  `token_hash` char(64) NOT NULL,
  `expires_at` datetime NOT NULL,
  `revoked_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `token_hash` (`token_hash`),
  KEY `fk_refresh_token_user` (`user_id`),
  CONSTRAINT `fk_refresh_token_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `refresh_tokens`
--

LOCK TABLES `refresh_tokens` WRITE;
/*!40000 ALTER TABLE `refresh_tokens` DISABLE KEYS */;
/*!40000 ALTER TABLE `refresh_tokens` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `reminder_tasks`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `reminder_tasks` (
  `id` char(36) NOT NULL,
  `plan_id` char(36) NOT NULL,
  `scheduled_at` datetime NOT NULL,
  `source_task_id` char(36) DEFAULT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING',
  `postponed_until` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_plan_schedule` (`plan_id`,`scheduled_at`),
  KEY `fk_task_source` (`source_task_id`),
  KEY `idx_reminder_tasks_scheduled_status` (`scheduled_at`,`status`),
  CONSTRAINT `fk_task_plan` FOREIGN KEY (`plan_id`) REFERENCES `medication_plans` (`id`),
  CONSTRAINT `fk_task_source` FOREIGN KEY (`source_task_id`) REFERENCES `reminder_tasks` (`id`),
  CONSTRAINT `reminder_tasks_chk_1` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'COMPLETED',_utf8mb4'MISSED',_utf8mb4'SKIPPED',_utf8mb4'POSTPONED',_utf8mb4'CANCELLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `reminder_tasks`
--

LOCK TABLES `reminder_tasks` WRITE;
/*!40000 ALTER TABLE `reminder_tasks` DISABLE KEYS */;
/*!40000 ALTER TABLE `reminder_tasks` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `roles`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `roles` (
  `code` varchar(32) NOT NULL,
  `name` varchar(64) NOT NULL,
  PRIMARY KEY (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `roles`
--

LOCK TABLES `roles` WRITE;
/*!40000 ALTER TABLE `roles` DISABLE KEYS */;
INSERT INTO `roles` VALUES ('ADMIN','管理员'),('DOCTOR','医生'),('REVIEW_DOCTOR','审核医生'),('USER','普通用户');
/*!40000 ALTER TABLE `roles` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `security_alarms`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `security_alarms` (
  `id` char(36) NOT NULL,
  `alarm_type` varchar(64) NOT NULL,
  `risk_level` varchar(16) NOT NULL,
  `trigger_user_id` char(36) DEFAULT NULL,
  `target_profile_id` char(36) DEFAULT NULL,
  `target_medicine_id` char(36) DEFAULT NULL,
  `request_summary` json DEFAULT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING',
  `restriction_active` tinyint(1) NOT NULL DEFAULT '0',
  `triggered_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_alarm_user` (`trigger_user_id`),
  KEY `fk_alarm_profile` (`target_profile_id`),
  KEY `fk_alarm_medicine` (`target_medicine_id`),
  KEY `idx_alarm_status_level` (`status`,`risk_level`,`triggered_at`),
  CONSTRAINT `fk_alarm_medicine` FOREIGN KEY (`target_medicine_id`) REFERENCES `medicines` (`id`),
  CONSTRAINT `fk_alarm_profile` FOREIGN KEY (`target_profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `fk_alarm_user` FOREIGN KEY (`trigger_user_id`) REFERENCES `users` (`id`),
  CONSTRAINT `security_alarms_chk_1` CHECK ((`risk_level` in (_utf8mb4'LOW',_utf8mb4'MEDIUM',_utf8mb4'HIGH'))),
  CONSTRAINT `security_alarms_chk_2` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'PROCESSING',_utf8mb4'CLOSED',_utf8mb4'FALSE_POSITIVE',_utf8mb4'ESCALATED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `security_alarms`
--

LOCK TABLES `security_alarms` WRITE;
/*!40000 ALTER TABLE `security_alarms` DISABLE KEYS */;
/*!40000 ALTER TABLE `security_alarms` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `special_medicine_catalog`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `special_medicine_catalog` (
  `id` char(36) NOT NULL,
  `medicine_id` char(36) NOT NULL,
  `regulatory_basis` varchar(500) NOT NULL,
  `effective_from` datetime NOT NULL,
  `effective_to` datetime DEFAULT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `maintained_by` char(36) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `medicine_id` (`medicine_id`),
  KEY `fk_special_catalog_maintainer` (`maintained_by`),
  CONSTRAINT `fk_special_catalog_maintainer` FOREIGN KEY (`maintained_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_special_catalog_medicine` FOREIGN KEY (`medicine_id`) REFERENCES `medicines` (`id`),
  CONSTRAINT `special_medicine_catalog_chk_1` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'INACTIVE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `special_medicine_catalog`
--

LOCK TABLES `special_medicine_catalog` WRITE;
/*!40000 ALTER TABLE `special_medicine_catalog` DISABLE KEYS */;
/*!40000 ALTER TABLE `special_medicine_catalog` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `special_medicine_requests`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `special_medicine_requests` (
  `id` char(36) NOT NULL,
  `profile_id` char(36) NOT NULL,
  `applicant_id` char(36) NOT NULL,
  `prescription_id` char(36) NOT NULL,
  `proof_file_key` varchar(255) DEFAULT NULL,
  `proof_file_hash` char(64) DEFAULT NULL,
  `stated_institution_name` varchar(160) NOT NULL,
  `stated_doctor_name` varchar(100) NOT NULL,
  `stated_effective_to` datetime NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING',
  `reviewer_id` char(36) DEFAULT NULL,
  `review_comment` varchar(1000) DEFAULT NULL,
  `reviewed_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_special_request_profile` (`profile_id`),
  KEY `fk_special_request_applicant` (`applicant_id`),
  KEY `fk_special_request_prescription` (`prescription_id`),
  KEY `fk_special_request_reviewer` (`reviewer_id`),
  CONSTRAINT `fk_special_request_applicant` FOREIGN KEY (`applicant_id`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_special_request_prescription` FOREIGN KEY (`prescription_id`) REFERENCES `prescriptions` (`id`),
  CONSTRAINT `fk_special_request_profile` FOREIGN KEY (`profile_id`) REFERENCES `medication_profiles` (`id`),
  CONSTRAINT `fk_special_request_reviewer` FOREIGN KEY (`reviewer_id`) REFERENCES `users` (`id`),
  CONSTRAINT `special_medicine_requests_chk_1` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED',_utf8mb4'EXPIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `special_medicine_requests`
--

LOCK TABLES `special_medicine_requests` WRITE;
/*!40000 ALTER TABLE `special_medicine_requests` DISABLE KEYS */;
/*!40000 ALTER TABLE `special_medicine_requests` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `user_roles`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_roles` (
  `user_id` char(36) NOT NULL,
  `role_code` varchar(32) NOT NULL,
  `granted_by` char(36) DEFAULT NULL,
  `granted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`user_id`,`role_code`),
  KEY `fk_user_roles_role` (`role_code`),
  KEY `fk_user_roles_granter` (`granted_by`),
  CONSTRAINT `fk_user_roles_granter` FOREIGN KEY (`granted_by`) REFERENCES `users` (`id`),
  CONSTRAINT `fk_user_roles_role` FOREIGN KEY (`role_code`) REFERENCES `roles` (`code`),
  CONSTRAINT `fk_user_roles_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `user_roles`
--

LOCK TABLES `user_roles` WRITE;
/*!40000 ALTER TABLE `user_roles` DISABLE KEYS */;
INSERT INTO `user_roles` VALUES ('8fa332db-8f2f-4c54-b5d0-ef63347e2216','USER',NULL,'2026-09-19 16:54:41');
/*!40000 ALTER TABLE `user_roles` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `users`
--

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `users` (
  `id` char(36) NOT NULL,
  `username` varchar(64) NOT NULL,
  `password_hash` varchar(100) NOT NULL,
  `display_name` varchar(100) NOT NULL,
  `phone_masked` varchar(32) DEFAULT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `username` (`username`),
  CONSTRAINT `users_chk_1` CHECK ((`status` in (_utf8mb4'ACTIVE',_utf8mb4'SUSPENDED',_utf8mb4'DISABLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='平台账号，不保存真实身份证信息';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `users`
--

LOCK TABLES `users` WRITE;
/*!40000 ALTER TABLE `users` DISABLE KEYS */;
INSERT INTO `users` VALUES ('8fa332db-8f2f-4c54-b5d0-ef63347e2216','zhangsan','$2a$10$vCYayOCMLk4tJfhy/NWR6eKAwneaHx70r0QhMhMXiCR4Vgs9yYhM2','张三',NULL,'ACTIVE','2026-09-19 16:54:42','2026-09-19 16:54:42');
/*!40000 ALTER TABLE `users` ENABLE KEYS */;
UNLOCK TABLES;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

-- Dump completed on 2026-09-20  1:07:45
