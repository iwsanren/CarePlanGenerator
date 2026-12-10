# No secret is a Terraform variable: passwords and tokens go straight into SSM Parameter Store
# (deploy/aws/put-secrets.ps1) and therefore never appear in the state file.

variable "aws_region" {
  description = "Region of the AWS project."
  type        = string
  default     = "eu-north-1"
}

variable "aws_profile" {
  description = "Local AWS CLI profile (aws login --profile ...)."
  type        = string
  default     = "careplan"
}

variable "instance_type" {
  description = "4 GiB is enough to run the stack; images are built elsewhere."
  type        = string
  default     = "c7i-flex.large"
}

variable "root_volume_gb" {
  description = "Size of the encrypted root volume: system, images, databases and swap."
  type        = number
  default     = 20
}

variable "auto_stop_hours" {
  description = "The instance shuts itself down this long after booting, so that it is not left running. 0 = never."
  type        = number
  default     = 6
}

variable "budget_limit_usd" {
  description = "Monthly budget. Alerts count the real cost, before free-tier credits."
  type        = number
  default     = 10
}

variable "alert_email" {
  description = "Receives the budget alerts."
  type        = string

  validation {
    condition     = can(regex("^[^@ ]+@[^@ ]+$", var.alert_email))
    error_message = "alert_email must be an e-mail address."
  }
}

variable "repository_url" {
  description = "Public Git repository the instance reads the compose file and scripts from."
  type        = string
  default     = "https://github.com/iwsanren/CarePlanGenerator"
}
