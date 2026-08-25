output "bucket_name" {
  description = "メール添付ファイル用S3バケット名"
  value       = aws_s3_bucket.mail.bucket
}

output "bucket_arn" {
  description = "メール添付ファイル用S3バケットARN"
  value       = aws_s3_bucket.mail.arn
}
