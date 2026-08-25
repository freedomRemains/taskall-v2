# メール添付ファイル(issue #98、メール解析バッチ)の保存先S3バケット。
# 60日でオブジェクトを自動失効させ、ストレージ費用の際限ない増加を防ぐ(MAIL行自体も
# 60日で物理削除されるため、S3側のライフサイクルルールもそれに合わせる)。

terraform {
  required_version = ">= 1.5.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
  }
}

data "aws_caller_identity" "current" {}

# [許容リスク: CKV_AWS_18] メール添付ファイル専用の非公開バケットのため、アクセスログ用バケットは費用最小方針で見送る
# [許容リスク: CKV2_AWS_62] メール添付ファイル専用バケットのためイベント通知は不要と判断
# [許容リスク: CKV_AWS_144] メール添付ファイル専用バケットのため、クロスリージョンレプリケーションは費用最小方針で見送る
# [許容リスク: CKV_AWS_145] SSE-S3(AES256)による暗号化で十分と判断し、KMS CMKは費用最小方針で見送る
resource "aws_s3_bucket" "mail" {
  #checkov:skip=CKV_AWS_18:メール添付ファイル専用の非公開バケットのため、アクセスログ用バケットは費用最小方針で見送る
  #checkov:skip=CKV2_AWS_62:メール添付ファイル専用バケットのためイベント通知は不要と判断
  #checkov:skip=CKV_AWS_144:メール添付ファイル専用バケットのため、クロスリージョンレプリケーションは費用最小方針で見送る
  #checkov:skip=CKV_AWS_145:SSE-S3(AES256)による暗号化で十分と判断し、KMS CMKは費用最小方針で見送る
  bucket = "${var.project_name}-mail-${data.aws_caller_identity.current.account_id}"

  tags = {
    Name    = "${var.project_name}-mail"
    Project = var.project_name
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "mail" {
  bucket = aws_s3_bucket.mail.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "mail" {
  bucket = aws_s3_bucket.mail.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# MAIL_ANALYSIS_BATCHの60日物理削除方針(documents/design/2000009_comp_mypage_design.md)に
# 合わせ、添付ファイル自体も60日でS3側から自動失効させる(checkov: CKV2_AWS_61)
resource "aws_s3_bucket_lifecycle_configuration" "mail" {
  bucket = aws_s3_bucket.mail.id

  rule {
    id     = "expire-attachments"
    status = "Enabled"

    filter {}

    expiration {
      days = var.attachment_expiration_days
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }
}
