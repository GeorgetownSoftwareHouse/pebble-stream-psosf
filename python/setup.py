# Copyright 2026 Georgetown Software House, Inc.
# SPDX-License-Identifier: Apache-2.0
"""The package's metadata is in pyproject.toml. This file only marks the wheel
as platform-specific: it carries libpsosf, a native library, so its files must
not be treated as pure Python, which auditwheel and PyPI check."""

from setuptools import setup
from setuptools.dist import Distribution


class BinaryDistribution(Distribution):
    def has_ext_modules(self):
        return True


setup(distclass=BinaryDistribution)
