variable "project_name" {
  description = "リソース命名に使うプロジェクト名の接頭辞"
  type        = string
}

variable "attachment_expiration_days" {
  description = "メール添付ファイルをS3から自動失効させるまでの日数(MAIL行の物理削除サイクルと合わせる)"
  type        = number
  default     = 60
}
