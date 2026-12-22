-- Pandoc filter for the HTML version of the guide.  It colors the J73
-- listings as the LaTeX listings style does (preamble.tex): reserved words,
-- implementation parameters and comments each get a class for the style
-- sheet (html/style.css).  The two word lists are read from preamble.tex,
-- so the PDF and the HTML version cannot differ.  The filter also marks
-- program output, command sessions and other files, and gives the boxes
-- (pitfall, implnote) their headings.

local keywords, params = {}, {}
do
  local f = assert(io.open("preamble.tex"))
  local text = f:read("a")
  f:close()
  local function words(class, into)
    local list = text:match("morekeywords=%[" .. class .. "%]{([^}]*)}")
    for w in list:gmatch("[%w_]+") do into[w:upper()] = true end
  end
  words("1", keywords)
  words("2", params)
end

local function esc(s)
  return (s:gsub("&", "&amp;"):gsub("<", "&lt;"):gsub(">", "&gt;"))
end

local function span(class, s)
  return '<span class="' .. class .. '">' .. esc(s) .. "</span>"
end

-- The text of a J73 fragment as HTML.  As in the listings style, the prime
-- and the dollar sign are letters, and a comment runs from " to the next "
-- or from % to the next %, across lines.
local function j73(src)
  local out, i, n = {}, 1, #src
  while i <= n do
    local c = src:sub(i, i)
    if c == '"' or c == "%" then
      local j = src:find(c, i + 1, true) or n
      out[#out + 1] = span("comment", src:sub(i, j))
      i = j + 1
    elseif c:match("[%a$']") then
      local w = src:match("^[%w$']+", i)
      local upper = w:upper()
      if keywords[upper] then
        out[#out + 1] = span("keyword", w)
      elseif params[upper] then
        out[#out + 1] = span("param", w)
      else
        out[#out + 1] = esc(w)
      end
      i = i + #w
    else
      out[#out + 1] = esc(c)
      i = i + 1
    end
  end
  return table.concat(out)
end

-- A command session: the command lines (beginning with "$ ") in bold.
local function session(src)
  local out = {}
  for line in (src .. "\n"):gmatch("(.-)\n") do
    if line:sub(1, 2) == "$ " then
      out[#out + 1] = span("prompt", line)
    else
      out[#out + 1] = esc(line)
    end
  end
  return table.concat(out, "\n")
end

local function pre(class, html)
  return pandoc.RawBlock("html", '<pre class="' .. class .. '"><code>' .. html .. "</code></pre>")
end

-- The text of a Java source as HTML: its reserved words in the color of
-- the J73 reserved words, its comments in that of the J73 comments, as the
-- listings style java does.
local java_keywords = {}
for w in ([[abstract boolean break byte case catch char class continue default do
  double else enum extends final finally float for if implements import instanceof
  int interface long new null package private protected public return short static
  super switch this throw throws true false try void while var record]]):gmatch("%a+") do
  java_keywords[w] = true
end

local function java(src)
  local out, i, n = {}, 1, #src
  while i <= n do
    local two = src:sub(i, i + 1)
    local c = src:sub(i, i)
    if two == "//" then
      local j = (src:find("\n", i, true) or n + 1) - 1
      out[#out + 1] = span("comment", src:sub(i, j))
      i = j + 1
    elseif two == "/*" then
      local _, j = src:find("*/", i + 2, true)
      j = j or n
      out[#out + 1] = span("comment", src:sub(i, j))
      i = j + 1
    elseif c == '"' then
      local j = i + 1
      while j <= n and src:sub(j, j) ~= '"' do
        if src:sub(j, j) == "\\" then j = j + 1 end
        j = j + 1
      end
      out[#out + 1] = esc(src:sub(i, j))
      i = j + 1
    elseif c:match("[%a_]") then
      local w = src:match("^[%w_]+", i)
      out[#out + 1] = java_keywords[w] and span("keyword", w) or esc(w)
      i = i + #w
    else
      out[#out + 1] = esc(c)
      i = i + 1
    end
  end
  return table.concat(out)
end

function CodeBlock(el)
  local style = el.attributes["style"]
  local language = el.attributes["language"]
  if style == "session" then
    return pre("session", session(el.text))
  elseif style == "output" or style == "plain" then
    return pre(style, esc(el.text))
  elseif language == "Java" then
    return pre("java", java(el.text))
  elseif language and language ~= "J73" then
    return pre("other", esc(el.text))
  end
  return pre("j73", j73(el.text))
end

-- Appendices: the LaTeX source numbers them A, B, ... after \appendix,
-- which pandoc ignores. Their chapter labels begin with "app-"; they are
-- given the letters here and left out of the section numbering, as are
-- their sections, numbered A.1, A.2, ...
local appendix = 0
local appendix_letter = {}
local current_letter = nil
local section = 0
function Header(el)
  if el.level == 1 then
    current_letter = nil
    if el.identifier:match("^app%-") then
      appendix = appendix + 1
      local letter = string.char(64 + appendix)
      appendix_letter[el.identifier] = letter
      current_letter = letter
      section = 0
      el.classes:insert("unnumbered")
      table.insert(el.content, 1, pandoc.Str("Appendix " .. letter .. ": "))
      return el
    end
  elseif current_letter and el.level == 2 and not el.classes:includes("unnumbered") then
    section = section + 1
    local number = current_letter .. "." .. section
    if el.identifier ~= "" then
      appendix_letter[el.identifier] = number
    end
    el.classes:insert("unnumbered")
    table.insert(el.content, 1, pandoc.Space())
    table.insert(el.content, 1, pandoc.Str(number))
    return el
  end
end

-- A reference to an appendix, or to a section of one, shows its letter or
-- number, not the chapter number that pandoc counts on through the
-- appendices.
function Pandoc(doc)
  return doc:walk {
    Link = function(el)
      local letter = appendix_letter[el.attributes["reference"] or ""]
      if letter and el.attributes["reference-type"] == "ref" then
        el.content = {pandoc.Str(letter)}
        return el
      end
    end
  }
end

-- Pandoc reads \code (\lstinline) and \cmd (\texttt) alike.  J73 in the
-- text is written in capitals; text that begins with a small letter is a
-- file name, a command or C, and is not colored.
function Code(el)
  if el.text:match("^%l") then
    return pandoc.RawInline("html", "<code>" .. esc(el.text) .. "</code>")
  end
  return pandoc.RawInline("html", '<code class="j73">' .. j73(el.text) .. "</code>")
end

-- Pandoc writes most formulas as HTML, but keeps square roots and some
-- fractions as TeX; they become a root sign and a slash.
function Math(el)
  local s = el.text:gsub("\\sqrt{(.-)}", "√%1"):gsub("\\frac{(.-)}{(.-)}", "%1/%2")
  if s ~= el.text then
    return pandoc.Math(el.mathtype, s)
  end
end

-- The boxes of preamble.tex.  Pandoc does not know tcolorbox and keeps
-- the environments as blocks with their name as class.
local box_title = {pitfall = "Pitfall.", implnote = "Implementation note."}

function Div(el)
  for class, title in pairs(box_title) do
    if el.classes:includes(class) then
      local first = el.content[1]
      if first and (first.t == "Para" or first.t == "Plain") then
        first.content:insert(1, pandoc.Space())
        first.content:insert(1, pandoc.Strong(pandoc.Str(title)))
      else
        el.content:insert(1, pandoc.Para(pandoc.Strong(pandoc.Str(title))))
      end
      el.classes = pandoc.List {"box", class}
      return el
    end
  end
end

-- The license, which the PDF gives on the title page (\publishers in
-- book.tex, which pandoc does not read), under the title of the HTML book.
function Meta(m)
  local url = "https://creativecommons.org/publicdomain/zero/1.0/"
  m["abstract-title"] = "License"
  m.abstract = pandoc.MetaBlocks {
    pandoc.Para {
      pandoc.Str("This book is dedicated to the public domain under the "),
      pandoc.Link("Creative Commons CC0 1.0 Universal Public Domain Dedication", url),
      pandoc.Str(".")
    }
  }
  return m
end
