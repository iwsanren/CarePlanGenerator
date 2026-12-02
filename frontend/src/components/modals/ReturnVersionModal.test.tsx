import { describe, expect, it, vi } from 'vitest'
import { fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MAX_REASON_LENGTH, ReturnVersionModal } from './ReturnVersionModal'

function open(props: Partial<React.ComponentProps<typeof ReturnVersionModal>> = {}) {
  const onClose = vi.fn()
  const onSubmit = vi.fn()
  render(<ReturnVersionModal open onClose={onClose} onSubmit={onSubmit} {...props} />)
  return { onClose, onSubmit }
}

const reasonBox = () => screen.getByLabelText('Reason (required)')
const returnButton = () => screen.getByRole('button', { name: 'Return this version' })

describe('ReturnVersionModal', () => {
  it('renders nothing while closed', () => {
    const { container } = render(<ReturnVersionModal open={false} onClose={vi.fn()} onSubmit={vi.fn()} />)

    expect(container).toBeEmptyDOMElement()
  })

  it('is a dialog that says what a return means, and starts without a reason', () => {
    open()

    expect(screen.getByRole('dialog', { name: 'Return this version' })).toBeInTheDocument()
    expect(screen.getByText(/stays returned/)).toBeInTheDocument()
    expect(reasonBox()).toHaveValue('')
    expect(returnButton()).toBeDisabled()
    expect(screen.getByText('0/1000')).toBeInTheDocument()
  })

  it('a reason of only spaces is no reason', async () => {
    open()

    await userEvent.type(reasonBox(), '    ')

    expect(returnButton()).toBeDisabled()
    expect(screen.getByText('0/1000')).toBeInTheDocument()
  })

  it('sends the reason without the spaces around it', async () => {
    const { onSubmit } = open()

    await userEvent.type(reasonBox(), '  Dose is wrong  ')
    await userEvent.click(returnButton())

    expect(onSubmit).toHaveBeenCalledWith('Dose is wrong')
    expect(screen.getByText('13/1000')).toBeInTheDocument() // counted without the spaces, like what is sent
  })

  it('the longest reason is allowed; one character more is refused here already', () => {
    open()

    fireEvent.change(reasonBox(), { target: { value: 'x'.repeat(MAX_REASON_LENGTH) } })
    expect(returnButton()).toBeEnabled()
    expect(screen.getByText('1000/1000')).toBeInTheDocument()

    fireEvent.change(reasonBox(), { target: { value: 'x'.repeat(MAX_REASON_LENGTH + 1) } })
    expect(returnButton()).toBeDisabled()
    expect(screen.getByText(/1001\/1000/)).toHaveTextContent('the reason is too long')
  })

  it('shows the refusal it is given, and Cancel closes', async () => {
    const { onClose } = open({ error: 'The reason is too long' })

    expect(screen.getByRole('alert')).toHaveTextContent('The reason is too long')
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('while sending, nothing can be pressed again', async () => {
    open({ submitting: true })
    await userEvent.type(reasonBox(), 'a reason')

    expect(screen.getByRole('button', { name: 'Returning…' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeDisabled()
  })
})
