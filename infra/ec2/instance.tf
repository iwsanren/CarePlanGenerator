data "aws_ssm_parameter" "ubuntu" {
  name = "/aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id"
}

resource "aws_instance" "app" {
  ami                    = nonsensitive(data.aws_ssm_parameter.ubuntu.value)
  instance_type          = var.instance_type
  subnet_id              = aws_subnet.public.id
  vpc_security_group_ids = [aws_security_group.web.id]
  iam_instance_profile   = aws_iam_instance_profile.instance.name

  # "shutdown" inside the machine stops it (it can be started again); it does not terminate it.
  instance_initiated_shutdown_behavior = "stop"

  # IMDSv2 only, and a hop limit of 1: containers cannot reach the instance's credentials.
  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  root_block_device {
    volume_type           = "gp3"
    volume_size           = var.root_volume_gb
    encrypted             = true
    delete_on_termination = true
  }

  user_data = templatefile("${path.module}/user_data.sh.tftpl", {
    region          = var.aws_region
    backup_bucket   = aws_s3_bucket.backups.bucket
    repository_url  = var.repository_url
    auto_stop_hours = var.auto_stop_hours
  })

  tags = { Name = "careplan-prod" }

  # The databases live on the root volume. A newer Ubuntu image or an edited first-boot script must not replace the
  # machine on the next apply; replace it on purpose with: terraform apply -replace=aws_instance.app
  lifecycle {
    ignore_changes = [ami, user_data]
  }

  depends_on = [aws_route_table_association.public, aws_iam_role_policy.instance]
}
