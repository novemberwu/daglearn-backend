#!/usr/bin/env python3
import unittest
import os
import tempfile
from manage_railway_env import parse_env_file

class TestManageRailwayEnv(unittest.TestCase):

    def setUp(self):
        # Create a temporary file for .env testing
        self.temp_dir = tempfile.TemporaryDirectory()
        self.env_file_path = os.path.join(self.temp_dir.name, "test.env")

    def tearDown(self):
        self.temp_dir.cleanup()

    def test_given_standard_key_value_pairs_when_parsing_then_extracts_correct_values(self):
        # Given - A standard single-line .env content
        content = """
        SIMPLE_KEY=simple_value
        PORT=8080
        FORCE_RESEED=false
        """
        with open(self.env_file_path, 'w', encoding='utf-8') as f:
            f.write(content)

        # When - The parser executes
        parsed_vars = parse_env_file(self.env_file_path)

        # Then - Assert simple key-value pairs are correctly extracted
        self.assertEqual(parsed_vars.get("SIMPLE_KEY"), "simple_value")
        self.assertEqual(parsed_vars.get("PORT"), "8080")
        self.assertEqual(parsed_vars.get("FORCE_RESEED"), "false")

    def test_given_quoted_and_escaped_strings_when_parsing_then_unescapes_correctly(self):
        # Given - A .env content with single and double quotes, including escapes
        content = """
        DOUBLE_QUOTED="hello \\n world"
        SINGLE_QUOTED='hello \\t world'
        """
        with open(self.env_file_path, 'w', encoding='utf-8') as f:
            f.write(content)

        # When - The parser executes
        parsed_vars = parse_env_file(self.env_file_path)

        # Then - Assert double quotes are stripped and backslash n is unescaped, single quotes stay raw
        self.assertEqual(parsed_vars.get("DOUBLE_QUOTED"), "hello \n world")
        self.assertEqual(parsed_vars.get("SINGLE_QUOTED"), "hello \\t world")

    def test_given_multiline_pem_key_when_parsing_then_preserves_multiline_structure_exactly(self):
        # Given - A multiline PKCS#8 private RSA key (the critical failure point of the old script)
        pem_content = (
            "-----BEGIN PRIVATE KEY-----\n"
            "MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQDhHjB6\n"
            "yYpCjdf8j9Wk5g1bUaVjR8zF8aA/mD8z...\n"
            "-----END PRIVATE KEY-----"
        )
        content = f'JWT_PRIVATE_KEY_PEM="{pem_content}"\n'
        with open(self.env_file_path, 'w', encoding='utf-8') as f:
            f.write(content)

        # When - The parser executes
        parsed_vars = parse_env_file(self.env_file_path)

        # Then - Assert that the full multiline PEM key is extracted exactly as-is
        self.assertEqual(parsed_vars.get("JWT_PRIVATE_KEY_PEM"), pem_content)

    def test_given_comments_and_blank_lines_when_parsing_then_skips_them(self):
        # Given - A .env with full-line comments, inline comments, and blank lines
        content = """
        # This is a full-line comment
        ACTIVE_KEY=active_value # This is an inline comment
        
        # Another comment
        PORT=9000
        """
        with open(self.env_file_path, 'w', encoding='utf-8') as f:
            f.write(content)

        # When - The parser executes
        parsed_vars = parse_env_file(self.env_file_path)

        # Then - Assert keys are parsed and comments/blank lines are skipped
        self.assertEqual(parsed_vars.get("ACTIVE_KEY"), "active_value")
        self.assertEqual(parsed_vars.get("PORT"), "9000")
        self.assertNotIn("This is a full-line comment", parsed_vars)

if __name__ == "__main__":
    unittest.main()
