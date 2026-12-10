terraform {
  required_version = ">= 1.6.0"

  required_providers {
    aws = {
      source = "hashicorp/aws"
      # 6.23 or later, so that the short-lived credentials of "aws login" are understood.
      version = "~> 6.23"
    }
  }
}

provider "aws" {
  region  = var.aws_region
  profile = var.aws_profile

  default_tags {
    tags = {
      Project = "careplan-generator"
      Managed = "terraform"
    }
  }
}
