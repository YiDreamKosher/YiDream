"""Public entry point stays usable before sign-in and describes shipped Android features."""
from html.parser import HTMLParser
import html
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
PAGE = ROOT / 'site/client/index.html'


class Page(HTMLParser):
    def __init__(self, source):
        super().__init__()
        self.tags = []
        self.feed(source)

    def handle_starttag(self, tag, attrs):
        self.tags.append((tag, dict(attrs)))


class PublicSiteTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = PAGE.read_text()
        cls.page = Page(cls.source)
        cls.copy = json.loads(re.search(r'<script type="application/json" id="siteCopy">(.*?)</script>', cls.source, re.S)[1])

    def test_public_destinations_and_every_local_anchor_are_resolvable(self):
        links = [a['href'] for tag, a in self.page.tags if tag in ('a', 'link') and 'href' in a]
        self.assertIn('https://yidreamkosher.github.io/YiDream-Suite/admin/', links)
        self.assertIn('https://yidreamkosher.github.io/YiDream-Suite/admin/?apply=1', links)
        self.assertIn('https://yidreamkosher.github.io/YiDream-Suite/privacy.html', links)
        self.assertIn('https://yidreamkosher.github.io/YiDream/admin/yidream.apk', links)
        self.assertIn('./installer.html', links)
        self.assertIn('https://github.com/YiDreamKosher/YiDream/releases/latest', links)
        self.assertIn('mailto:yiddishdream@gmail.com', links)
        self.assertFalse(any('wa.me' in target for target in links))
        ids = [a['id'] for _, a in self.page.tags if 'id' in a]
        self.assertEqual(len(ids), len(set(ids)))
        for target in links:
            self.assertNotIn('qinfrance', target.lower())
            self.assertFalse(target.startswith(('javascript:', 'http:')))
            if target.startswith('#'):
                self.assertIn(target[1:], ids)

    def test_four_complete_languages_and_a_useful_no_javascript_french_page(self):
        self.assertEqual(set(self.copy), {'fr', 'en', 'he', 'yi'})
        keys = set(self.copy['fr'])
        for locale, strings in self.copy.items():
            self.assertEqual(set(strings), keys, locale)
            for key, value in strings.items():
                self.assertIsInstance(value, str)
                self.assertTrue(value.strip(), (locale, key))
        for _, attrs in self.page.tags:
            if 'data-i18n' in attrs:
                self.assertIn(attrs['data-i18n'], keys)
        for key in ('heroFirst', 'lead', 'download', 'setupNote', 'answerOffline', 'answerWeb'):
            self.assertIn(html.escape(self.copy['fr'][key]), self.source.split('<script')[0])
        self.assertNotIn('createTreeWalker', self.source)

    def test_site_uses_the_authentic_logo_without_cropping_or_fake_controls(self):
        images = [a for tag, a in self.page.tags if tag == 'img']
        self.assertTrue(images)
        self.assertTrue(all(a['src'] == 'icons/yidream-original.png' for a in images))
        self.assertTrue((ROOT / 'webadb/assets/icons/yidream-original.png').is_file())
        self.assertTrue(any(tag == 'link' and a.get('rel') == 'icon' and a.get('href') == 'icons/yidream-original.png' for tag, a in self.page.tags))
        self.assertFalse(any(tag in ('form', 'input', 'iframe') for tag, _ in self.page.tags))
        self.assertNotIn('filterSave', self.source)
        self.assertNotIn('YZ MDM', self.source)
        initial = re.search(r'id="releaseVersion"[^>]*>([^<]+)<', self.source)[1]
        self.assertEqual(initial, 'Android')
        self.assertIn('prefers-reduced-motion', self.source)
        self.assertIn('focus-visible', self.source)

    def test_qin_guide_discloses_the_activation_requirement_and_starts_without_usb_actions(self):
        guide = (ROOT / 'site/client/installer.html').read_text()
        tags = Page(guide).tags
        elements = {a['id']: a for _, a in tags if 'id' in a}
        for key in ('usb-connect', 'usb-install-app', 'usb-disconnect'):
            self.assertIn('hidden', elements[key])
        self.assertEqual(elements['usb-consent']['type'], 'checkbox')
        self.assertEqual(elements['usb-status']['role'], 'status')
        self.assertIn('approuvé par un administrateur', guide)
        self.assertIn(('script', {'type': 'module', 'src': './installer.js'}), tags)


if __name__ == '__main__':
    unittest.main()
